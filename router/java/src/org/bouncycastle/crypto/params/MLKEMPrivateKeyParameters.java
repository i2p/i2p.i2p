package org.bouncycastle.crypto.params;
 
import java.util.Arrays;
import javax.security.auth.Destroyable;

import org.bouncycastle.crypto.kems.mlkem.MLKEMEngine;
import org.bouncycastle.util.Util;

public class MLKEMPrivateKeyParameters
    extends MLKEMKeyParameters
    implements Destroyable
{
    public static final int BOTH = 0;
    public static final int SEED_ONLY = 1;
    public static final int EXPANDED_KEY = 2;

    final byte[] s;
    final byte[] hpk;
    final byte[] nonce;
    final byte[] t;
    final byte[] rho;
    final byte[] seed;

    private final int prefFormat;

    private volatile boolean destroyed;

    public MLKEMPrivateKeyParameters(MLKEMParameters params, byte[] s, byte[] hpk, byte[] nonce, byte[] t, byte[] rho)
    {
        this(params, s, hpk, nonce, t, rho, null);
    }

    public MLKEMPrivateKeyParameters(MLKEMParameters params, byte[] s, byte[] hpk, byte[] nonce, byte[] t, byte[] rho, byte[] seed)
    {
        super(true, params);

        this.s = cloneWithCheck(s);
        this.hpk = cloneWithCheck(hpk);
        this.nonce = cloneWithCheck(nonce);
        this.t = cloneWithCheck(t);
        this.rho = cloneWithCheck(rho);
        this.seed = cloneWithCheck(seed);
        this.prefFormat = BOTH;

        validate();
    }

    public MLKEMPrivateKeyParameters(MLKEMParameters params, byte[] encoding)
    {
        this(params, encoding, null);
    }

    public MLKEMPrivateKeyParameters(MLKEMParameters params, byte[] encoding, MLKEMPublicKeyParameters pubKey)
    {
        super(true, params);

        MLKEMEngine eng = MLKEMEngine.getInstance(params);

        if (encoding.length != MLKEMEngine.SeedBytes &&
            encoding.length != eng.getIndCpaSecretKeyBytes() + eng.getIndCpaPublicKeyBytes() + 2 * MLKEMEngine.SymBytes)
        {
            throw new IllegalArgumentException("'encoding' has invalid length");
        }

        if (encoding.length == MLKEMEngine.SeedBytes)
        {
            byte[][] keyData = eng.generateKemKeyPairInternal(
                Arrays.copyOfRange(encoding, 0, MLKEMEngine.SymBytes),
                Arrays.copyOfRange(encoding, MLKEMEngine.SymBytes, encoding.length));
            this.s = keyData[2];
            this.hpk = keyData[3];
            this.nonce = keyData[4];
            this.t = keyData[0];
            this.rho = keyData[1];
            this.seed = keyData[5];
        }
        else
        {
            int index = 0;
            this.s = Arrays.copyOfRange(encoding, 0, eng.getIndCpaSecretKeyBytes());
            index += eng.getIndCpaSecretKeyBytes();
            this.t = Arrays.copyOfRange(encoding, index, index + eng.getIndCpaPublicKeyBytes() - MLKEMEngine.SymBytes);
            index += eng.getIndCpaPublicKeyBytes() - MLKEMEngine.SymBytes;
            this.rho = Arrays.copyOfRange(encoding, index, index + 32);
            index += 32;
            this.hpk = Arrays.copyOfRange(encoding, index, index + 32);
            index += 32;
            this.nonce = Arrays.copyOfRange(encoding, index, index + MLKEMEngine.SymBytes);
            this.seed = null;
        }

        validate();

        if (pubKey != null)
        {
            if (!Util.constantTimeAreEqual(this.t, pubKey.t) || !Util.constantTimeAreEqual(this.rho, pubKey.rho))
            {
                throw new IllegalArgumentException("passed in public key does not match private values");
            }
        }

        this.prefFormat = (seed == null) ? EXPANDED_KEY : BOTH;
    }

    private MLKEMPrivateKeyParameters(MLKEMPrivateKeyParameters params, int preferredFormat)
    {
        super(true, params.getParameters());

        this.s = Util.clone(params.s);
        this.t = Util.clone(params.t);
        this.rho = Util.clone(params.rho);
        this.hpk = Util.clone(params.hpk);
        this.nonce = Util.clone(params.nonce);
        this.seed = Util.clone(params.seed);
        this.prefFormat = preferredFormat;

        validate();
    }

    private void validate()
    {
        MLKEMEngine engine = MLKEMEngine.getInstance(getParameters());
        if (!engine.checkPrivateKey(getEncoded()))
        {
            throw new IllegalArgumentException("'encoding' fails hash check");
        }
    }

    /** @deprecated Use {@link #withPreferredFormat(int)} instead. */
    public MLKEMPrivateKeyParameters getParametersWithFormat(int format)
    {
        return withPreferredFormat(format); 
    }

    /**
     * Return a copy of this key with the given preferred encoding format. The copy holds its own copy of the
     * key material, so destroying either object leaves the other usable.
     *
     * @param format the preferred format: {@link #BOTH}, {@link #SEED_ONLY} or {@link #EXPANDED_KEY}.
     * @return a new key object with the given preferred format.
     * @throws IllegalStateException if this key has been destroyed, or a seed format is asked for and there is no seed.
     */
    public MLKEMPrivateKeyParameters withPreferredFormat(int format)
    {
        if (destroyed)
        {
            throw new IllegalStateException("key destroyed");
        }

        switch (format)
        {
        case BOTH:
        case SEED_ONLY:
        {
            if (this.seed == null)
            {
                throw new IllegalStateException("no seed available");
            }
            break;
        }
        case EXPANDED_KEY:
            break;
        default:
            throw new IllegalArgumentException("unknown format");
        }

        return new MLKEMPrivateKeyParameters(this, format);
    }

    public int getPreferredFormat()
    {
        return prefFormat;
    }

    public byte[] getEncoded()
    {
        return cloneWithCheck(Util.concatenate(new byte[][]{s, t, rho, hpk, nonce}));
    }

    public byte[] getHPK()
    {
        return cloneWithCheck(hpk);
    }

    public byte[] getNonce()
    {
        return cloneWithCheck(nonce);
    }

    public byte[] getPublicKey()
    {
        return cloneWithCheck(MLKEMPublicKeyParameters.getEncoded(t, rho));
    }

    public MLKEMPublicKeyParameters getPublicKeyParameters()
    {
        return new MLKEMPublicKeyParameters(getParameters(), t, rho);
    }

    public byte[] getRho()
    {
        return cloneWithCheck(rho);
    }

    public byte[] getS()
    {
        return cloneWithCheck(s);
    }

    public byte[] getT()
    {
        return cloneWithCheck(t);
    }

    public byte[] getSeed()
    {
        return cloneWithCheck(seed);
    }

    /**
     * Zeroize the secret key material held by this object. Objects derived from this one, for example
     * through {@link #withPreferredFormat(int)}, hold their own copies and are not affected.
     */
    public synchronized void destroy()
    {
        if (!destroyed)
        {
            destroyed = true;
            Util.clear(s);
            Util.clear(hpk);
            Util.clear(nonce);
            Util.clear(t);
            Util.clear(rho);
            Util.clear(seed);
        }
    }

    public boolean isDestroyed()
    {
        return destroyed;
    }

    private byte[] cloneWithCheck(byte[] fieldValue)
    {
        byte[] rv = Util.clone(fieldValue);
        if (destroyed)
        {
            throw new IllegalStateException("key destroyed");
        }

        return rv;
     }
}
