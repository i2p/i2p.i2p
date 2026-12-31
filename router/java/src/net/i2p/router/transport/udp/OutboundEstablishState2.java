package net.i2p.router.transport.udp;

import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.UnknownHostException;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.southernstorm.noise.protocol.ChaChaPolyCipherState;
import com.southernstorm.noise.protocol.CipherState;
import com.southernstorm.noise.protocol.CipherStatePair;
import com.southernstorm.noise.protocol.HandshakeState;
import com.southernstorm.noise.protocol.NoiseInit;

import net.i2p.crypto.EncType;
import net.i2p.crypto.HKDF;
import net.i2p.crypto.KeyFactory;
import net.i2p.data.Base64;
import net.i2p.data.DataFormatException;
import net.i2p.data.DataHelper;
import net.i2p.data.Hash;
import net.i2p.data.SessionKey;
import net.i2p.data.i2np.I2NPMessage;
import net.i2p.data.router.RouterAddress;
import net.i2p.data.router.RouterIdentity;
import net.i2p.data.router.RouterInfo;
import net.i2p.router.RouterContext;
import static net.i2p.router.transport.udp.SSU2Util.*;
import net.i2p.time.BuildTime;
import net.i2p.util.Addresses;
import net.i2p.util.Log;

/**
 * Data for a new connection being established, where we initiated the 
 * connection with a remote peer.  In other words, we are Alice and
 * they are Bob.
 *
 * SSU2 only.
 *
 * @since 0.9.54
 */
class OutboundEstablishState2 extends OutboundEstablishState implements SSU2Payload.PayloadCallback {
    private InetSocketAddress _bobSocketAddress;
    private final UDPTransport _transport;
    private final long _sendConnID;
    private final long _rcvConnID;
    private final RouterAddress _routerAddress;
    private final Map<Hash, IntroState> _introducers;
    private final int _version;
    private long _token;
    private HandshakeState _handshakeState;
    // Bob's intro key, same for send and receive
    private final byte[] _headerEncryptKey1;
    private byte[] _sendHeaderEncryptKey2;
    private byte[] _rcvHeaderEncryptKey2;
    private final byte[] _rcvRetryHeaderEncryptKey2;
    private final int _mtu;
    private byte[] _sessReqForReTX;
    private byte[][] _sessConfForReTX;
    private long _timeReceived;
    // not adjusted for RTT
    private long _skew;
    private final boolean _shouldSendToken;
    private PeerState2 _pstate;

    private static final boolean SET_TOKEN = false;
    private static final long MAX_SKEW = 2*60*1000L;

    /**
     *  Per-introducer introduction states
     *  @since 0.9.55
     */
    public enum IntroState {
        // pending states
        // we may transition from these to another state
        // See EstablishmentManager.handlePendingIntro() for state machine

        /** nothing happened yet */
        INTRO_STATE_INIT,
        /** lookup for the introducer RI was sent */
        INTRO_STATE_LOOKUP_SENT,
        /** we have the introducer RI */
        INTRO_STATE_HAS_RI,
        /** we are connecting to the introducer */
        INTRO_STATE_CONNECTING,
        /** we are connected to this introducer */
        INTRO_STATE_CONNECTED,
        /** we sent the relay request to this introducer */
        INTRO_STATE_RELAY_REQUEST_SENT,
        /** we got a good relay response via this introducer */
        INTRO_STATE_RELAY_CHARLIE_ACCEPTED,

        // final states
        // we do not transition from these states

        /** introducer has expired */
        INTRO_STATE_EXPIRED,
        /** we tried to lookup the introducer RI, no luck */
        INTRO_STATE_LOOKUP_FAILED,
        /** we rejected this introducer for some reason */
        INTRO_STATE_REJECTED,
        /** we failed to connect to the introducer */
        INTRO_STATE_CONNECT_FAILED,
        /** he disconnected from us along the way */
        INTRO_STATE_DISCONNECTED,
        /** we failed to get a relay response from this introducer */
        INTRO_STATE_RELAY_RESPONSE_TIMEOUT,
        /** we got a rejection from this introducer */
        INTRO_STATE_BOB_REJECT,
        /** we got a rejection from Charlie via this introducer */
        INTRO_STATE_CHARLIE_REJECT,
        /** unspecified failure */
        INTRO_STATE_FAILED,
        /** this peer is not an introducer */
        INTRO_STATE_INVALID,
        /** this peer is us */
        INTRO_STATE_US,
        /** we got an accept from Charlie via this introducer */
        INTRO_STATE_SUCCESS
    }


    /**
     *  Prepare to start a new handshake with the given peer.
     *
     *  Caller must then check getState() and build a
     *  Token Request or Session Request to send to the peer.
     *
     *  @param claimedAddress an IP/port based RemoteHostId, or null if unknown
     *  @param remoteHostId non-null, == claimedAddress if direct, or a hash-based one if indirect
     *  @param remotePeer must have supported sig type
     *  @param needIntroduction should we ask Bob to be an introducer for us?
               ignored unless allowExtendedOptions is true
     *  @param introKey Bob's introduction key, as published in the netdb
     *  @param addr non-null
     */
    public OutboundEstablishState2(RouterContext ctx, UDPTransport transport, RemoteHostId claimedAddress,
                                   RemoteHostId remoteHostId, RouterIdentity remotePeer,
                                   String caps, boolean needIntroduction,
                                   SessionKey introKey, RouterAddress ra, UDPAddress addr, int version) throws IllegalArgumentException {
        super(ctx, claimedAddress, remoteHostId, remotePeer, needIntroduction, introKey, addr);
        _transport = transport;
        _shouldSendToken = shouldSendToken(caps);
        if (claimedAddress != null) {
            try {
                _bobSocketAddress = new InetSocketAddress(InetAddress.getByAddress(_bobIP), _bobPort);
            } catch (UnknownHostException uhe) {
                throw new IllegalArgumentException("bad IP", uhe);
            }
        }
        // We need the MTU so the Session Confirmed can fit the RI in
        int mtu = addr.getMTU();
        if (mtu == 0) {
            if (ra.getTransportStyle().equals(UDPTransport.STYLE2)) {
                mtu = PeerState2.DEFAULT_MTU;
            } else {
                if (_bobIP != null && _bobIP.length == 16)
                    mtu = PeerState2.DEFAULT_SSU_IPV6_MTU;
                else
                    mtu = PeerState2.DEFAULT_SSU_IPV4_MTU;
            }
        } else {
            // If too small, give up now
            if (mtu < PeerState2.MIN_MTU)
                throw new IllegalArgumentException("MTU " + mtu + " too small for " + remotePeer.getHash());
            if (ra.getTransportStyle().equals(UDPTransport.STYLE2)) {
                mtu = Math.min(mtu, PeerState2.MAX_MTU);
            } else {
                if (_bobIP != null && _bobIP.length == 16)
                    mtu = Math.min(Math.max(mtu, PeerState2.MIN_SSU_IPV6_MTU), PeerState2.MAX_SSU_IPV6_MTU);
                else
                    mtu = Math.min(Math.max(mtu, PeerState2.MIN_SSU_IPV4_MTU), PeerState2.MAX_SSU_IPV4_MTU);
            }
        }
        _mtu = mtu;
        _routerAddress = ra;
        _version = version;
        int intros = addr.getIntroducerCount();
        if (intros > 0) {
            _currentState = OutboundState.OB_STATE_PENDING_INTRO;
            // we will get a token in the relay response or hole punch
            _introducers = new HashMap<Hash, IntroState>(4);
            // Initial setup of per-introducer state tracking.
            // See EstablishmentManager.handlePendingIntro() for state machine
            for (int i = 0; i < intros; i++) {
                Hash h = addr.getIntroducerHash(i);
                if (h != null) {
                    IntroState istate;
                    long exp = addr.getIntroducerExpiration(i);
                    if (exp != 0 && exp < _establishBegin)
                        istate = IntroState.INTRO_STATE_EXPIRED;
                    else if (h.equals(_context.routerHash()))
                        istate = IntroState.INTRO_STATE_US;
                    else if (_context.banlist().isBanlisted(h))
                        istate = IntroState.INTRO_STATE_REJECTED;
                    else
                        istate = IntroState.INTRO_STATE_INIT;
                    _introducers.put(h, istate);
                }
            }
        } else if (claimedAddress != null) {
            _token = _transport.getEstablisher().getOutboundToken(_remoteHostId);
            if (_token != 0) {
                _currentState = OutboundState.OB_STATE_UNKNOWN;
                createNewState(ra);
            } else {
                _currentState = OutboundState.OB_STATE_NEEDS_TOKEN;
            }
            _introducers = null;
        } else {
            // i2pd bug fixed in 2.49.0/0.9.60, itag0-2 all zeros causes getIntroducerCount to be 0,
            // which gets us here
            throw new IllegalArgumentException("No address and no introducers for " + remotePeer.getHash());
        }

        _sendConnID = ctx.random().nextLong();
        // rcid == scid is not allowed
        long rcid;
        do {
            rcid = ctx.random().nextLong();
        } while (_sendConnID == rcid);
        _rcvConnID = rcid;

        byte[] ik = introKey.getData();
        _headerEncryptKey1 = ik;
        _sendHeaderEncryptKey2 = ik;
        //_rcvHeaderEncryptKey2 will be set after the Session Request message is created
        _rcvRetryHeaderEncryptKey2 = ik;
        if (_log.shouldDebug())
            _log.debug("New " + this);
    }

    /**
     *  After introduction
     *
     *  @since 0.9.55
     */
    public synchronized void introduced(byte[] ip, int port, long token) {
        if (_currentState != OutboundState.OB_STATE_PENDING_INTRO)
            return;
        introduced(ip, port);
        try {
            _bobSocketAddress = new InetSocketAddress(InetAddress.getByAddress(ip), port);
        } catch (UnknownHostException uhe) {
            throw new IllegalArgumentException("bad IP", uhe);
        }
        _token = token;
        createNewState(_routerAddress);
    }

    /**
     * Apply an authenticated hole punch. The packet source port may differ from
     * the port Charlie reported in the RelayResponse. Preserve the in-flight
     * handshake; the saved SessionRequest does not depend on the UDP endpoint.
     * Do not move the endpoint after a SessionCreated has been authenticated.
     *
     * @return true if the introduction is still awaiting the remote handshake
     */
    synchronized boolean introducedFromHolePunch(byte[] ip, int port, long token) {
        if (_currentState == OutboundState.OB_STATE_PENDING_INTRO) {
            introduced(ip, port, token);
            return true;
        }
        switch (_currentState) {
            case OB_STATE_INTRODUCED:
            case OB_STATE_REQUEST_SENT:
            case OB_STATE_REQUEST_SENT_NEW_TOKEN:
            case OB_STATE_RETRY_RECEIVED:
                break;
            default:
                return false;
        }
        if (!DataHelper.eq(ip, _bobIP))
            return false;
        if (_bobPort != port) {
            _bobPort = port;
            _remoteHostId = new RemoteHostId(ip, port);
            try {
                _bobSocketAddress = new InetSocketAddress(InetAddress.getByAddress(ip), port);
            } catch (UnknownHostException uhe) {
                throw new IllegalArgumentException("bad IP", uhe);
            }
            _nextSend = _context.clock().now();
        }
        return true;
    }

    /**
     *  This will be called 0 times if we don't have a token and never get a retry;
     *  once if we have a token;
     *  and twice if the token we had was bad and we got a retry.
     *  We must regenerate the handshake state if we get a new token, because
     *  we only save the full encrypted packet for retransmission, and
     *  the encryption changes if the token does.
     *
     *  caller must synch
     */
    private void createNewState(RouterAddress addr) {
        String ss = addr.getOption("s");
        if (ss == null)
            throw new IllegalArgumentException("no SSU2 S");
        byte[] publicKey = Base64.decode(ss);
        if (publicKey == null)
            throw new IllegalArgumentException("bad SSU2 S");
        if (publicKey.length != 32)
            throw new IllegalArgumentException("bad SSU2 S len");
        try {
            NoiseInit.PatternID pattern;
            KeyFactory hkf;
            switch (_version) {
                case 2:
                    pattern = NoiseInit.PatternID.XK_SSU2;
                    _handshakeState = new HandshakeState(pattern, HandshakeState.INITIATOR, _transport.getXDHFactory());
                    break;
                case 3:
                    pattern = NoiseInit.PatternID.XKHFS_512_SSU2;
                    //len += MAC_SIZE + EncType.MLKEM512_X25519_INT.getPubkeyLen();
                    hkf = _context.eciesEngine().getHybridKeyFactory(EncType.MLKEM512_X25519);
                    _handshakeState = new HandshakeState(pattern, HandshakeState.INITIATOR, _transport.getXDHFactory(), hkf);
                    break;
                case 4:
                    pattern = NoiseInit.PatternID.XKHFS_768_SSU2;
                    //len += MAC_SIZE + EncType.MLKEM768_X25519_INT.getPubkeyLen();
                    hkf = _context.eciesEngine().getHybridKeyFactory(EncType.MLKEM768_X25519);
                    _handshakeState = new HandshakeState(pattern, HandshakeState.INITIATOR, _transport.getXDHFactory(), hkf);
                    break;
                default:
                    throw new IllegalArgumentException("Bad version " + _version);
            }
        } catch (GeneralSecurityException gse) {
            throw new IllegalStateException("bad proto", gse);
        }
        _handshakeState.getRemotePublicKey().setPublicKey(publicKey, 0);
        _handshakeState.getLocalKeyPair().setKeys(_transport.getSSU2StaticPrivKey(), 0,
                                                  _transport.getSSU2StaticPubKey(), 0);
        // we must invalidate any old saved session request
        _sessReqForReTX = null;
    }
    
    private void processPayload(byte[] payload, int offset, int length, boolean isHandshake) throws GeneralSecurityException {
        try {
            int blocks = SSU2Payload.processPayload(_context, this, payload, offset, length, isHandshake, null);
            if (_log.shouldDebug())
                _log.debug("Processed " + blocks + " blocks on " + this);
        } catch (Exception e) {
            throw new GeneralSecurityException("Retry or Session Created payload error", e);
        }
    }

    /////////////////////////////////////////////////////////
    // begin payload callbacks
    /////////////////////////////////////////////////////////

    public void gotDateTime(long time) {
        _timeReceived = time;
    }

    public void gotOptions(byte[] options, boolean isHandshake) {
        if (_log.shouldDebug())
            _log.debug("Got OPTIONS block");
    }

    public void gotRI(RouterInfo ri, boolean isHandshake, boolean flood) throws DataFormatException {
        throw new DataFormatException("RI in Sess Created");
    }

    public void gotRIFragment(byte[] data, boolean isHandshake, boolean flood, boolean isGzipped, int frag, int totalFrags) {
        throw new IllegalStateException("RI in Sess Created");
    }

    public void gotAddress(byte[] ip, int port) {
        if (_log.shouldDebug())
            _log.debug("Got Address: " + Addresses.toString(ip, port));
        _aliceIP = ip;
        _alicePort = port;
    }

    public void gotRelayTagRequest() {
        throw new IllegalStateException("Relay tag req in Sess Created");
    }

    public void gotRelayTag(long tag) {
        if (_log.shouldDebug())
            _log.debug("Got relay tag " + tag);
        _receivedRelayTag = tag;
    }

    public void gotRelayRequest(byte[] data) {
        // won't be called, SSU2Payload will throw
    }

    public void gotRelayResponse(int status, byte[] data) {
        // won't be called, SSU2Payload will throw
    }

    public void gotRelayIntro(Hash aliceHash, byte[] data) {
        // won't be called, SSU2Payload will throw
    }

    public void gotPeerTest(int msg, int status, Hash h, byte[] data) {
        // won't be called, SSU2Payload will throw
    }

    public void gotToken(long token, long expires) {
        if (_log.shouldDebug())
            _log.debug("Got token: " + token + " expires " + DataHelper.formatTime(expires) + " on " + this);
        _transport.getEstablisher().addOutboundToken(_remoteHostId, token, expires);
    }

    public void gotI2NP(I2NPMessage msg) {
        throw new IllegalStateException("I2NP in Sess Created");
    }

    public void gotFragment(byte[] data, int off, int len, long messageId,int frag, boolean isLast) throws DataFormatException {
        throw new DataFormatException("I2NP in Sess Created");
    }

    public void gotACK(long ackThru, int acks, byte[] ranges) {
        throw new IllegalStateException("ACK in Sess Created");
    }

    public void gotTermination(int reason, long count) {
        if (_log.shouldWarn())
            _log.warn("Got TERMINATION block, reason: " + reason + " count: " + count + " on " + this);
        // this sets the state to FAILED
        fail();
        _transport.getEstablisher().receiveSessionDestroy(_remoteHostId, this);
        Hash bob = _remotePeer.calculateHash();
        if (reason == REASON_BANNED) {
            _context.banlist().banlistRouter(bob, "They banned us", null, null, _context.clock().now() + 2*60*60*1000);
        } else if (reason == REASON_MSG1) {
            // this is like a short ban
            _context.banlist().banlistRouter(bob, "They banned us", null, null, _context.clock().now() + 20*60*1000);
        } else if (reason == REASON_SKEW) {
            long sendOn = _timeReceived;
            long recvOn = _establishBegin;
            // Positive when we are ahead of them
            long skew = recvOn - sendOn;
            String skewString = DataHelper.formatDuration(Math.abs(skew));
            if (_log.shouldWarn())
                _log.warn("Failed, clock skew " + skewString + " on " + this);
            if (sendOn == 0) {
                // no datetime block
            } else if (sendOn < BuildTime.getEarliestTime() || sendOn > BuildTime.getLatestTime()) {
                // his problem
                _context.banlist().banlistRouter(skewString, bob, _x("Excessive clock skew: {0}"));
            } else {
                if (!_context.clock().getUpdatedSuccessfully()) {
                    // adjust the clock one time in desperation
                    _context.clock().setOffset(0 - skew, true);
                    if (skew != 0)
                        _log.logAlways(Log.WARN, "NTP failure, SSU2 adjusted clock by " + skewString +
                                                 " source router: " + bob.toBase64());

                    if (!_context.clock().getUpdatedSuccessfully()) {
                        // clock update was either rejected or is pending.
                        // ban the router briefly so the other transport does not try it,
                        // and we will get a 2nd opinion.
                        _context.banlist().banlistRouter(bob, _x("Excessive clock skew: {0}"), skewString, null, _context.clock().now() + 5*60*1000);
                    }
                } else {
                    _context.banlist().banlistRouter(skewString, bob, _x("Excessive clock skew: {0}"));
                }
            }
            _context.statManager().addRateData("udp.destroyedInvalidSkew", skew);
        }
        // TODO handle other cases
    }

    public void gotPathChallenge(RemoteHostId from, byte[] data) {
        // won't be called, SSU2Payload will throw
    }

    public void gotPathResponse(RemoteHostId from, byte[] data) {
        // won't be called, SSU2Payload will throw
    }

    /////////////////////////////////////////////////////////
    // end payload callbacks
    /////////////////////////////////////////////////////////

    // SSU 1 overrides

    /**
     *  Overridden to destroy the handshake state
     *  @since 0.9.56
     */
    @Override
    public synchronized void fail() {
        if (_handshakeState != null)
            _handshakeState.destroy();
        super.fail();
    }

    @Override
    public synchronized boolean validateSessionCreated() {
        // All validation is in receiveSessionCreated()
        boolean rv = _currentState == OutboundState.OB_STATE_CREATED_RECEIVED ||
                     _currentState == OutboundState.OB_STATE_CONFIRMED_COMPLETELY;
        return rv;
    }

    /**
     *  Overridden because we don't have to wait for Relay Response first.
     *
     *  @return true if we should send the SessionRequest now
     *  @since 0.9.55
     */
    @Override
    synchronized boolean receiveHolePunch() {
        if (_currentState == OutboundState.OB_STATE_PENDING_INTRO)
            _currentState = OutboundState.OB_STATE_INTRODUCED;
        else if (_currentState != OutboundState.OB_STATE_INTRODUCED)
            return false;
        if (_requestSentCount > 0)
            return false;
        long now = _context.clock().now();
        _nextSend = now;
        return true;
    }

    // SSU 2 things

    @Override
    public int getVersion() { return _version; }
    public long getSendConnID() { return _sendConnID; }
    public long getRcvConnID() { return _rcvConnID; }
    public long getToken() { return _token; }
    /**
     *  @return may be null
     */
/* unused, we only send token with termination now
    public EstablishmentManager.Token getNextToken() {
        if (_bobIP != null && _bobIP.length == 4 && _transport.isSymNatted())
            return null;
        return _transport.getEstablisher().getInboundToken(_remoteHostId);
    }
*/

    public HandshakeState getHandshakeState() { return _handshakeState; }
    public byte[] getSendHeaderEncryptKey1() { return _headerEncryptKey1; }
    public byte[] getRcvHeaderEncryptKey1() { return _headerEncryptKey1; }
    public byte[] getSendHeaderEncryptKey2() { return _sendHeaderEncryptKey2; }
    /**
     *  @return null before Session Request is sent (i.e. we sent a Token Request first)
     */
    public byte[] getRcvHeaderEncryptKey2() { return _rcvHeaderEncryptKey2; }
    public byte[] getRcvRetryHeaderEncryptKey2() { return _rcvRetryHeaderEncryptKey2; }
    public InetSocketAddress getSentAddress() { return _bobSocketAddress; }

    /**
     *  What is the largest packet we can send to the peer?
     *  Only used for Session Confirmed packets.
     *  Session Request is very small (except for MLKEM768).
     */
    public int getMTU() {
        // To avoid PMTU problems on brokered IPv6 tunnels, make it the minimum.
        // Data phase will probe and increase if possible
        if ((_bobIP == null || _bobIP.length == 16) && _version != 4)
            return PeerState2.MIN_MTU;
        boolean ipv6 = _bobIP != null && _bobIP.length == 16;
        return Math.min(_mtu, _transport.getMTU(ipv6));
    }

    public synchronized void receiveRetry(UDPPacket packet) throws GeneralSecurityException {
        try {
            locked_receiveRetry(packet);
        } catch (GeneralSecurityException gse) {
            if (_log.shouldDebug())
                _log.debug("Retry error", gse);
            // fail inside synch rather than have Est. Mgr. do it to prevent races
            fail();
            throw gse;
        }
    }

    /**
     *  @since 0.9.56
     */
    private void locked_receiveRetry(UDPPacket packet) throws GeneralSecurityException {
        DatagramPacket pkt = packet.getPacket();
        SocketAddress from = pkt.getSocketAddress();
        if (!from.equals(_bobSocketAddress))
            throw new GeneralSecurityException("Address mismatch: req: " + _bobSocketAddress + " conf: " + from);
        int off = pkt.getOffset();
        int len = pkt.getLength();
        byte data[] = pkt.getData();
        long rid = DataHelper.fromLong8(data, off);
        if (rid != _rcvConnID)
            throw new GeneralSecurityException("Conn ID mismatch: 1: " + _rcvConnID + " 2: " + rid);
        long sid = DataHelper.fromLong8(data, off + SRC_CONN_ID_OFFSET);
        if (sid != _sendConnID)
            throw new GeneralSecurityException("Conn ID mismatch: 1: " + _sendConnID + " 2: " + sid);
        long token = DataHelper.fromLong8(data, off + TOKEN_OFFSET);
        // continue and decrypt even if token == 0 to get and log termination reason
        if (token != 0) {
            if (token != _token) {
                if (_currentState == OutboundState.OB_STATE_REQUEST_SENT_NEW_TOKEN) {
                    // we already got a retry with a different token
                    throw new GeneralSecurityException("Token mismatch: expected: " + _token + " got: " + token);
                }
                _token = token;
                // we must reset key2 because we are sending a different SessionRequest,
                // so requestSent() will recreate it
                _rcvHeaderEncryptKey2 = null;
            }
        }
        int version = data[off + VERSION_OFFSET] & 0xff;
        if (version != _version && _log.shouldWarn())
            _log.warn("Incoming retry version mismatch was " + _version + " now " + version);
        _timeReceived = 0;
        ChaChaPolyCipherState chacha = new ChaChaPolyCipherState();
        chacha.initializeKey(_headerEncryptKey1, 0);
        long n = DataHelper.fromLong(data, off + PKT_NUM_OFFSET, 4);
        chacha.setNonce(n);
        try {
            // decrypt in-place
            chacha.decryptWithAd(data, off, LONG_HEADER_SIZE,
                                 data, off + LONG_HEADER_SIZE, data, off + LONG_HEADER_SIZE, len - LONG_HEADER_SIZE);
            processPayload(data, off + LONG_HEADER_SIZE, len - (LONG_HEADER_SIZE + MAC_LEN), true);
        } finally {
            chacha.destroy();
        }
        packetReceived();
        if (_currentState == OutboundState.OB_STATE_VALIDATION_FAILED) {
            // termination block received
            return;
        }
        // generally will be with termination, so do this check after
        if (token == 0)
            throw new GeneralSecurityException("Bad token 0 in retry");
        // we do the state check here, after all the validation,
        // so we can check for termination first.
        if (_currentState != OutboundState.OB_STATE_TOKEN_REQUEST_SENT &&
            _currentState != OutboundState.OB_STATE_REQUEST_SENT) {
            // not fatal
            if (_log.shouldWarn())
                _log.warn("Got out-of-order Retry with token " + token + " on: " + this);
            // retransmit session request, rate limit
            _nextSend = Math.max(_context.clock().now(), _lastSend + 750);
            return;
        }
        if (_timeReceived == 0)
            throw new GeneralSecurityException("No DateTime block in Retry");
        // _nextSend is now(), from packetReceived()
        _skew = _nextSend - _timeReceived;
        if (_skew > MAX_SKEW || _skew < 0 - MAX_SKEW)
            throw new GeneralSecurityException("Skew exceeded in Retry: " + _skew);
        // required, but we don't really need it until Session Created, just check there
        //if (_aliceIP == null)
        //    throw new GeneralSecurityException("No Address block in Retry");
        createNewState(_routerAddress);
        if (_log.shouldDebug())
            _log.debug("Received a retry token " + token + " on " + this);
        _currentState = OutboundState.OB_STATE_RETRY_RECEIVED;
    }

    public synchronized void receiveSessionCreated(UDPPacket packet) throws GeneralSecurityException {
        try {
            locked_receiveSessionCreated(packet);
        } catch (GeneralSecurityException gse) {
            if (_log.shouldDebug()) {
                DatagramPacket pkt = packet.getPacket();
                byte data[] = pkt.getData();
                int off = pkt.getOffset();
                int len = pkt.getLength();
                _log.debug("Session create error, State at failure: " + _handshakeState + '\n' + net.i2p.util.HexDump.dump(data, off, len), gse);
            }
            // fail inside synch rather than have Est. Mgr. do it to prevent races
            fail();
            throw gse;
        }
    }

    /**
     *  @since 0.9.56
     */
    private void locked_receiveSessionCreated(UDPPacket packet) throws GeneralSecurityException {
        if (_currentState != OutboundState.OB_STATE_REQUEST_SENT &&
            _currentState != OutboundState.OB_STATE_REQUEST_SENT_NEW_TOKEN) {
            // ignore dups
            if (_log.shouldLog(Log.WARN))
                _log.warn("Invalid state for session created: " + this);
            return;
        }
        if (_log.shouldDebug())
            _log.debug("Received a session created on " + this);

        DatagramPacket pkt = packet.getPacket();
        SocketAddress from = pkt.getSocketAddress();
        if (!from.equals(_bobSocketAddress))
            throw new GeneralSecurityException("Address mismatch: req: " + _bobSocketAddress + " created: " + from);
        int off = pkt.getOffset();
        int len = pkt.getLength();
        byte data[] = pkt.getData();
        long rid = DataHelper.fromLong8(data, off);
        if (rid != _rcvConnID)
            throw new GeneralSecurityException("Conn ID mismatch: 1: " + _rcvConnID + " 2: " + rid);
        long sid = DataHelper.fromLong8(data, off + SRC_CONN_ID_OFFSET);
        if (sid != _sendConnID)
            throw new GeneralSecurityException("Conn ID mismatch: 1: " + _sendConnID + " 2: " + sid);
        int version = data[off + VERSION_OFFSET] & 0xff;
        if (version != _version && _log.shouldWarn())
            _log.warn("Incoming session created version mismatch was " + _version + " now " + version);

        _handshakeState.mixHash(data, off, LONG_HEADER_SIZE);
        //if (_log.shouldDebug())
        //    _log.debug("State after mixHash 2: " + _handshakeState);

        // decrypt in-place
        _handshakeState.readMessage(data, off + LONG_HEADER_SIZE, len - LONG_HEADER_SIZE, data, off + LONG_HEADER_SIZE);
        //if (_log.shouldDebug())
        //    _log.debug("State after sess cr: " + _handshakeState);
        _timeReceived = 0;
        int overhead = LONG_HEADER_SIZE + KEY_LEN + MAC_LEN;
        switch (_version) {
            case 2:
                break;
            case 3:
                overhead += MAC_LEN + EncType.MLKEM512_X25519_CT.getPubkeyLen();
                break;
            case 4:
                overhead += MAC_LEN + EncType.MLKEM768_X25519_CT.getPubkeyLen();
                break;
            default:
                throw new IllegalArgumentException("Bad version " + _version);
        }
        processPayload(data, off + LONG_HEADER_SIZE, len - overhead, true);
        packetReceived();
        if (_currentState == OutboundState.OB_STATE_VALIDATION_FAILED) {
            // termination block received
            return;
        }
        if (_timeReceived == 0)
            throw new GeneralSecurityException("No DateTime block in Session Created");
        // EstablishmentManager.sendConfirmation() will validate IP but expects it non-null
        if (_aliceIP == null)
            throw new GeneralSecurityException("No Address block in Session Created");
        // _nextSend is now(), from packetReceived()
        if (_requestSentCount == 1)
            _rtt = (int) (_nextSend - _requestSentTime);
        _skew = (_nextSend - _timeReceived) - (_rtt / 2);
        if (!_context.clock().getUpdatedSuccessfully() &&
            _timeReceived > BuildTime.getEarliestTime() &&
            _timeReceived < BuildTime.getLatestTime()) {
            // adjust the clock one time, so we don't have to wait for NTCP to do it
            _context.clock().setOffset(0 - _skew, true);
            if (_skew != 0) {
                String skewString = DataHelper.formatDuration(Math.abs(_skew));
                Hash bob = _remotePeer.calculateHash();
                _log.logAlways(Log.WARN, "NTP failure, SSU2 adjusted clock by " + skewString +
                                         " source router: " + bob.toBase64());
            }
        }
        // Unlikely, we would have gotten a termination from him and failed already,
        // unless our skew limit is stricter than bob's.
        if (_skew > MAX_SKEW || _skew < 0 - MAX_SKEW)
            throw new GeneralSecurityException("Skew exceeded in Session Created: " + _skew);
        _sessReqForReTX = null;
        _sendHeaderEncryptKey2 = SSU2Util.hkdf(_context, _handshakeState.getChainingKey(), "SessionConfirmed");

        _currentState = OutboundState.OB_STATE_CREATED_RECEIVED;
    }

    /**
     * Note that we just sent a token request packet.
     * and save them for retransmission
     */
    public synchronized void tokenRequestSent(DatagramPacket packet) {
        OutboundState old = _currentState;
        requestSent();
        if (old == OutboundState.OB_STATE_NEEDS_TOKEN)
            _currentState = OutboundState.OB_STATE_TOKEN_REQUEST_SENT;
        // don't bother saving for retx, just make a new one every time
    }

    /**
     * note that we just sent the SessionRequest packet
     * and save it for retransmission
     */
    public synchronized void requestSent(DatagramPacket pkt) {
        OutboundState old = _currentState;
        requestSent();
        if (_sessReqForReTX == null) {
            // store pkt for retx
            byte data[] = pkt.getData();
            int off = pkt.getOffset();
            int len = pkt.getLength();
            _sessReqForReTX = new byte[len];
            System.arraycopy(data, off, _sessReqForReTX, 0, len);
            if (_requestSentCount > 1) {
                // fixup the counter and delay because we also called
                // requestSent() when sending the token request
                _requestSentCount = 1;
                _nextSend = _lastSend + RETRANSMIT_DELAY;
            }
        }
        // handshake state will null out if we got a retry
        if (_rcvHeaderEncryptKey2 == null)
            _rcvHeaderEncryptKey2 = SSU2Util.hkdf(_context, _handshakeState.getChainingKey(), "SessCreateHeader");
        if (old == OutboundState.OB_STATE_RETRY_RECEIVED)
            _currentState = OutboundState.OB_STATE_REQUEST_SENT_NEW_TOKEN;
    }

    /**
     * note that we just sent the SessionConfirmed packets
     * and save them for retransmission
     *
     * @return the new PeerState2, may also be retrieved from getPeerState()
     */
    public synchronized PeerState2 confirmedPacketsSent(UDPPacket[] packets) {
        if (_sessConfForReTX == null) {
            // store pkts for retx
            _sessConfForReTX = new byte[packets.length][];
            for (int i = 0; i < packets.length; i++) {
                DatagramPacket pkt = packets[i].getPacket();
                byte data[] = pkt.getData();
                int off = pkt.getOffset();
                int len = pkt.getLength();
                byte[] save = new byte[len];
                System.arraycopy(data, off, save, 0, len);
                _sessConfForReTX[i] = save;
                if (_log.shouldDebug())
                    _log.debug("Sess conf pkt " + i + '/' + packets.length + " bytes: " + len);
            }
            if (_rcvHeaderEncryptKey2 == null)
                _rcvHeaderEncryptKey2 = SSU2Util.hkdf(_context, _handshakeState.getChainingKey(), "SessCreateHeader");


            // split()
            // The CipherStates are from d_ab/d_ba,
            // not from k_ab/k_ba, so there's no use for
            // HandshakeState.split()
            byte[] ckd = _handshakeState.getChainingKey();
            byte[] k_ab = new byte[32];
            byte[] k_ba = new byte[32];
            HKDF hkdf = new HKDF(_context);
            hkdf.calculate(ckd, ZEROLEN, k_ab, k_ba, 0);
            // generate keys
            byte[] d_ab = new byte[32];
            byte[] h_ab = new byte[32];
            byte[] d_ba = new byte[32];
            byte[] h_ba = new byte[32];
            hkdf.calculate(k_ab, ZEROLEN, INFO_DATA, d_ab, h_ab, 0);
            hkdf.calculate(k_ba, ZEROLEN, INFO_DATA, d_ba, h_ba, 0);
            ChaChaPolyCipherState sender = new ChaChaPolyCipherState();
            sender.initializeKey(d_ab, 0);
            ChaChaPolyCipherState rcvr = new ChaChaPolyCipherState();
            rcvr.initializeKey(d_ba, 0);
          /****
            if (_log.shouldDebug())
                _log.debug("split()\nGenerated Chain key:              " + Base64.encode(ckd) +
                           "\nGenerated split key for A->B:     " + Base64.encode(k_ab) +
                           "\nGenerated split key for B->A:     " + Base64.encode(k_ba) +
                           "\nGenerated encrypt key for A->B:   " + Base64.encode(d_ab) +
                           "\nGenerated encrypt key for B->A:   " + Base64.encode(d_ba) +
                           "\nIntro key for Alice:              " + Base64.encode(_transport.getSSU2StaticIntroKey()) +
                           "\nIntro key for Bob:                " + Base64.encode(_sendHeaderEncryptKey1) +
                           "\nGenerated header key 2 for A->B:  " + Base64.encode(h_ab) +
                           "\nGenerated header key 2 for B->A:  " + Base64.encode(h_ba));
            ****/
            Arrays.fill(ckd, (byte) 0);
            Arrays.fill(k_ab, (byte) 0);
            Arrays.fill(k_ba, (byte) 0);
            Arrays.fill(d_ab, (byte) 0);
            Arrays.fill(d_ba, (byte) 0);
            _handshakeState.destroy();
            if (_requestSentCount == 1)
                _rtt = (int) ( _context.clock().now() - _lastSend );
            _pstate = new PeerState2(_context, _transport, _bobSocketAddress,
                                     _remotePeer.calculateHash(),
                                     false, _rtt, sender, rcvr,
                                     _sendConnID, _rcvConnID,
                                     _headerEncryptKey1, h_ab, h_ba, _version, _shouldSendToken);
            _currentState = OutboundState.OB_STATE_CONFIRMED_COMPLETELY;
            _pstate.confirmedPacketsSent(_sessConfForReTX);
            // PS2.super adds CLOCK_SKEW_FUDGE that doesn't apply here
            _pstate.adjustClockSkew(_skew - (_rtt / 2) - PeerState.CLOCK_SKEW_FUDGE);
            _pstate.setHisMTU(_mtu);
            _pstate.setOurAddress(_aliceIP, _alicePort);
        }
        confirmedPacketsSent();
        return _pstate;
    }

    /**
     * @return null if not sent or already got the session created
     */
    public synchronized UDPPacket getRetransmitSessionRequestPacket() {
        if (_sessReqForReTX == null)
            return null;
        UDPPacket packet = UDPPacket.acquire(_context, false);
        DatagramPacket pkt = packet.getPacket();
        byte data[] = pkt.getData();
        int off = pkt.getOffset();
        System.arraycopy(_sessReqForReTX, 0, data, off, _sessReqForReTX.length);
        pkt.setLength(_sessReqForReTX.length);
        pkt.setSocketAddress(_bobSocketAddress);
        packet.setMessageType(PacketBuilder2.TYPE_SREQ);
        packet.setPriority(PacketBuilder2.PRIORITY_HIGH);
        requestSent();
        return packet;
    }

    /**
     * @return null if we have not sent the session confirmed
     */
    public synchronized PeerState2 getPeerState() {
        _currentState = OutboundState.OB_STATE_CONFIRMED_COMPLETELY;
        return _pstate;
    }

    /**
     * @return non-null current state for the SSU2 introducer specified,
     *         or INTRO_STATE_INVALID if peer is not an SSU2 introducer
     * @since 0.9.55
     */
    public IntroState getIntroState(Hash h) {
        IntroState rv;
        if (_introducers == null) {
            rv = IntroState.INTRO_STATE_INVALID;
        } else {
            synchronized(_introducers) {
                rv = _introducers.get(h);
            }
            if (rv == null)
                rv = IntroState.INTRO_STATE_INVALID;
        }
        return rv;
    }

    /**
     * Set the current state for the SSU2 introducer specified
     * @since 0.9.55
     */
    public void setIntroState(Hash h, IntroState state) {
        if (_introducers == null)
            return;
        IntroState old;
        synchronized(_introducers) {
            old = _introducers.put(h, state);
        }
        if (old != state && _log.shouldDebug())
            _log.debug("Change state for introducer " + h.toBase64() + " from " + old + " to " + state + " on " + this);
    }

    /**
     * A relay request was sent to the SSU2 introducer specified
     * @since 0.9.55
     */
    public void introSent(Hash h) {
        setIntroState(h, IntroState.INTRO_STATE_RELAY_REQUEST_SENT);
        introSent();
    }

    /**
     *  @since 0.9.70
     */
    public static boolean shouldSendToken(String caps) {
        return caps.indexOf('R') >= 0 &&
               (caps.indexOf('f') >= 0 ||
                (caps.indexOf('L') < 0 &&
                 caps.indexOf('E') < 0 &&
                 caps.indexOf('G') < 0));
    }

    @Override
    public String toString() {
        return "OES" + _version + ' ' + _remotePeer.getHash().toBase64().substring(0, 6) + ' ' + _remoteHostId +
               " lifetime: " + DataHelper.formatDuration(getLifetime()) +
               " Rcv ID: " + _rcvConnID +
               " Send ID: " + _sendConnID +
               " Token: " + _token +
               ' ' + _currentState +
               (_introducers != null ? (" Introducers: " + _introducers.toString()) : "");
    }

    /**
     *  Mark a string for extraction by xgettext and translation.
     *  Use this only in static initializers.
     *  It does not translate!
     *  @return s
     *  @since 0.9.57
     */
    private static final String _x(String s) {
        return s;
    }
}
