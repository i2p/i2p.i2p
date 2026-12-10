/******************************************************************
*
*	CyberHTTP for Java
*
*	Copyright (C) Satoshi Konno 2002-2003
*
*	File: HostInterface.java
*
*	Revision;
*
*	05/12/03
*		- first revision.
*	05/13/03
*		- Added support for IPv6 and loopback address.
*	02/15/04
*		- Added the following methods to set only a interface.
*		- setInterface(), getInterfaces(), hasAssignedInterface()
*	06/30/04
*		- Moved the package from org.cybergarage.http to org.cybergarage.net.
*	06/30/04
*		- Theo Beisch <theo.beisch@gmx.de>
*		- Changed isUseAddress() to isUsableAddress().
*	
******************************************************************/

package org.cybergarage.net;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.Vector;

import org.cybergarage.util.Debug;

public class HostInterface
{
	////////////////////////////////////////////////
	//	Constants
	////////////////////////////////////////////////
	
	public static boolean USE_LOOPBACK_ADDR = false;
	public static boolean USE_ONLY_IPV4_ADDR = false;
	public static boolean USE_ONLY_IPV6_ADDR = false;
	 
	////////////////////////////////////////////////
	//	Network Interfaces
	////////////////////////////////////////////////
	
	private static String ifAddress = "";
	public final static int IPV4_BITMASK =  0x0001;
	public final static int IPV6_BITMASK =  0x0010;
	public final static int LOCAL_BITMASK = 0x0100;

	public final static void setInterface(String ifaddr)
	{
		ifAddress = ifaddr;
	}
	
	public final static String getInterface()
	{
		return ifAddress;
	}
	
	private final static boolean hasAssignedInterface()
	{
		return (0 < ifAddress.length()) ? true : false;
	}
	
	////////////////////////////////////////////////
	//	Network Interfaces
	////////////////////////////////////////////////

	// Thanks for Theo Beisch (10/27/04)
	
	private final static boolean isUsableAddress(InetAddress addr)
	{
		if (USE_LOOPBACK_ADDR == false) {
			if (addr.isLoopbackAddress() == true)
				return false;
		}
		if (USE_ONLY_IPV4_ADDR == true) {
			if (addr instanceof Inet6Address)
				return false;
		}
		if (USE_ONLY_IPV6_ADDR == true) {
			if (addr instanceof Inet4Address)
				return false;
		}
		return true;
	}

	// Interfaces that are down cannot be bound or reached, and loopback interfaces are only
	// usable when loopback addresses are enabled (#44).
	private static final boolean isUsableInterface(NetworkInterface ni) {
		try {
			if (!ni.isUp()) return false;
			if (!USE_LOOPBACK_ADDR && ni.isLoopback()) return false;
		} catch (SocketException e) {
			return false;
		}
		return true;
	}

	/**
	 * Returns a snapshot of the usable host addresses.
	 *
	 * <p>Callers that need several addresses should use this method instead of combining {@link
	 * #getNHostAddresses()} and {@link #getHostAddress(int)}, so that the count and the addresses
	 * come from the same enumeration even if the network configuration changes in between.
	 *
	 * @return usable host addresses, or an empty array if none are available
	 */
	public static final String[] getHostAddresses() {
		if (hasAssignedInterface()) return new String[] {getInterface()};
		ArrayList<String> hostAddrs = new ArrayList<String>();
		try {
			Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
			while (nis != null && nis.hasMoreElements()) {
				NetworkInterface ni = nis.nextElement();
				if (!isUsableInterface(ni)) continue;
				Enumeration<InetAddress> addrs = ni.getInetAddresses();
				while (addrs.hasMoreElements()) {
					InetAddress addr = addrs.nextElement();
					if (!isUsableAddress(addr))
						continue;
					String host = addr.getHostAddress();
					// if (addr instanceof Inet6Address)
					//	host = "[" + host + "]";
					hostAddrs.add(host);
				}
			}
		}
		catch(Exception e){
			Debug.warning(e);
		};
		return hostAddrs.toArray(new String[0]);
	}

	public static final int getNHostAddresses() {
		return getHostAddresses().length;
	}

	/**
	 * 
	 * @param ipfilter
	 * @param interfaces
	 * @return InetAddress[]
	 * @since 1.8.0
	 */
	public final static InetAddress[] getInetAddress(int ipfilter,String[] interfaces){
		Enumeration<NetworkInterface> nis;
		if(interfaces!=null){
			Vector<NetworkInterface> iflist = new Vector<NetworkInterface>();
			for (int i = 0; i < interfaces.length; i++) {
				NetworkInterface ni;
				try {
					ni = NetworkInterface.getByName(interfaces[i]);
				} catch (SocketException e) {
					continue;
				}
				if(ni != null) iflist.add(ni);

			}
			nis = iflist.elements();
		}else{
			try {
				nis = NetworkInterface.getNetworkInterfaces();
			} catch (SocketException e) {
				return null;
			}
		}		
		ArrayList<InetAddress> addresses = new ArrayList<InetAddress>();
		while (nis.hasMoreElements()){
			NetworkInterface ni = nis.nextElement();			
			try {
				if (!ni.isUp()) continue;
			} catch (SocketException e) {
				continue;
			}
			Enumeration<InetAddress> addrs = ni.getInetAddresses();
			while (addrs.hasMoreElements()) {
				InetAddress addr = addrs.nextElement();
				if(((ipfilter & LOCAL_BITMASK)==0) && addr.isLoopbackAddress())
					continue;
				
				if (((ipfilter & IPV4_BITMASK)!=0) && addr instanceof Inet4Address ) {						
					addresses.add(addr);
				}else if (((ipfilter & IPV6_BITMASK)!=0) && addr instanceof Inet6Address) {
					addresses.add(addr);
				}
			}
		}
		return addresses.toArray(new InetAddress[]{});
	}
	
	
	public final static String getHostAddress(int n)
	{
		String[] hostAddrs = getHostAddresses();
		if (n < 0 || hostAddrs.length <= n) return "";
		return hostAddrs[n];
	}

	////////////////////////////////////////////////
	//	isIPv?Address
	////////////////////////////////////////////////
	
	public final static boolean isIPv6Address(String host)
	{
		try {
			InetAddress addr = InetAddress.getByName(host);
			if (addr instanceof Inet6Address)
				return true;
			return false;
		}
		catch (Exception e) {}
		return false;
	}

	public final static boolean isIPv4Address(String host)
	{
		try {
			InetAddress addr = InetAddress.getByName(host);
			if (addr instanceof Inet4Address)
				return true;
			return false;
		}
		catch (Exception e) {}
		return false;
	}

	////////////////////////////////////////////////
	//	hasIPv?Interfaces
	////////////////////////////////////////////////

	public final static boolean hasIPv4Addresses()
	{
		String[] hostAddrs = getHostAddresses();
		for (int n = 0; n < hostAddrs.length; n++) {
			String addr = hostAddrs[n];
			if (isIPv4Address(addr))
				return true;
		}
		return false;
	}

	public final static boolean hasIPv6Addresses()
	{
		String[] hostAddrs = getHostAddresses();
		for (int n = 0; n < hostAddrs.length; n++) {
			String addr = hostAddrs[n];
			if (isIPv6Address(addr))
				return true;
		}
		return false;
	}

	////////////////////////////////////////////////
	//	hasIPv?Interfaces
	////////////////////////////////////////////////

	public final static String getIPv4Address()
	{
		String[] hostAddrs = getHostAddresses();
		for (int n = 0; n < hostAddrs.length; n++) {
			String addr = hostAddrs[n];
			if (isIPv4Address(addr))
				return addr;
		}
		return "";
	}

	public final static String getIPv6Address()
	{
		String[] hostAddrs = getHostAddresses();
		for (int n = 0; n < hostAddrs.length; n++) {
			String addr = hostAddrs[n];
			if (isIPv6Address(addr))
				return addr;
		}
		return "";
	}

	////////////////////////////////////////////////
	//	getHostURL
	////////////////////////////////////////////////
	
	public final static String getHostURL(String host, int port, String uri)
	{
		String hostAddr = host;
		if (isIPv6Address(host) == true)
			hostAddr = "[" + host + "]";
		return 
			"http://" +
			hostAddr + 
			":" + Integer.toString(port) +
			uri;
	}
	
}
