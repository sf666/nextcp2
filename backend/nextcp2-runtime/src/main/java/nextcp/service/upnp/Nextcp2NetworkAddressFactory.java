package nextcp.service.upnp;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import org.apache.commons.lang.StringUtils;
import org.jupnp.transport.impl.NetworkAddressFactoryImpl;
import org.jupnp.transport.spi.InitializationException;
import org.jupnp.transport.spi.NoNetworkException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class Nextcp2NetworkAddressFactory extends NetworkAddressFactoryImpl {

	private static final Logger log = LoggerFactory.getLogger(Nextcp2NetworkAddressFactory.class.getName());

	private String bindNetworkInterface = null;

	private static List<String> usableInterfaces = new ArrayList<String>();
	
	public Nextcp2NetworkAddressFactory(int streamListenPort, int multicastResponsePort) throws InitializationException {
		this(streamListenPort, multicastResponsePort, null);
	}

	public Nextcp2NetworkAddressFactory(int streamListenPort, int multicastResponsePort, String bindInterface)
		throws InitializationException {
		super(streamListenPort, multicastResponsePort);
		this.bindNetworkInterface = bindInterface;
		discoverNetworkInterfaces();
		discoverBindAddresses();
		if ((networkInterfaces.size() == 0 || bindAddresses.size() == 0)) {
			log.warn("No usable network interface or addresses found");
			if (requiresNetworkInterface()) {
				throw new NoNetworkException("Could not discover any usable network interfaces and/or addresses");
			}
		}
	}

	
	public static List<String> getUsableInterfaces() {
		return usableInterfaces;
	}
	
	@Override
	protected void discoverNetworkInterfaces() throws InitializationException {
		bindAddresses.clear();
		networkInterfaces.clear();
		usableInterfaces.clear();
		
		try {
			Enumeration<NetworkInterface> interfaceEnumeration = NetworkInterface.getNetworkInterfaces();
			List<NetworkInterface> candidates = new ArrayList<>();
			for (NetworkInterface iface : Collections.list(interfaceEnumeration)) {
				log.trace("Analyzing network interface: {}", iface.getDisplayName());
				if (isUsableNetworkInterface(iface)) {
					usableInterfaces.add(iface.getDisplayName());
					candidates.add(iface);
				}
			}
			if (!StringUtils.isBlank(bindNetworkInterface)) {
				for (NetworkInterface iface : candidates) {
					if (iface.getDisplayName().equalsIgnoreCase(bindNetworkInterface)) {
						networkInterfaces.add(iface);
						log.info("Using configured network interface: {}", iface.getDisplayName());
					}
				}
			} else {
				NetworkInterface routeInterface = getRouteInterface();
				List<InterfaceCandidate> eligible = new ArrayList<>();
				for (NetworkInterface iface : candidates) {
					if (iface.supportsMulticast() && Collections.list(iface.getInetAddresses()).stream()
						.anyMatch(address -> isUsableAddress(iface, address))) {
						eligible.add(new InterfaceCandidate(iface, iface.equals(routeInterface),
							isVirtualInterface(iface.getName(), iface.getDisplayName(), iface.isVirtual()), iface.isPointToPoint()));
					}
				}
				InterfaceCandidate chosen = chooseInterface(eligible);
				if (chosen != null) {
					networkInterfaces.add(chosen.networkInterface());
					log.info("Automatically selected network interface: {} ({})", chosen.networkInterface().getDisplayName(),
						chosen.route() && !chosen.pointToPoint() ? "route probe" : "fallback");
				} else {
					log.warn("No multicast-capable IPv4 interface found; falling back to all usable interfaces");
					networkInterfaces.addAll(candidates);
				}
			}
		} catch (Exception ex) {
			throw new InitializationException("Could not analyze local network interfaces: " + ex, ex);
		}
	}

	/**
	 * Describes one eligible UPnP interface for automatic selection.
	 */
	record InterfaceCandidate(NetworkInterface networkInterface, boolean route, boolean virtual, boolean pointToPoint) { }

	/**
	 * Prefers the probe route, then a regular interface, then a virtual interface, and finally a point-to-point interface.
	 */
	static InterfaceCandidate chooseInterface(List<InterfaceCandidate> candidates) {
		InterfaceCandidate regular = null;
		InterfaceCandidate virtual = null;
		InterfaceCandidate pointToPoint = null;
		for (InterfaceCandidate candidate : candidates) {
			if (candidate.pointToPoint()) {
				if (pointToPoint == null) {
					pointToPoint = candidate;
				}
			} else if (candidate.route()) {
				return candidate;
			} else if (candidate.virtual()) {
				if (virtual == null) {
					virtual = candidate;
				}
			} else if (regular == null) {
				regular = candidate;
			}
		}
		return regular != null ? regular : virtual != null ? virtual : pointToPoint;
	}

	static boolean isVirtualInterface(String name, String displayName, boolean virtual) {
		String lowerName = name.toLowerCase(Locale.ROOT);
		return virtual || (displayName != null && displayName.toLowerCase(Locale.ROOT).contains("virtual")) ||
			lowerName.equals("docker0") || lowerName.startsWith("br-") || lowerName.startsWith("veth");
	}

	/**
	 * Finds the interface used to route to TEST-NET-1. UDP connect selects a route without sending packets.
	 * A policy or specific route to this destination can differ from the default route.
	 */
	private static NetworkInterface getRouteInterface() {
		try (DatagramSocket socket = new DatagramSocket()) {
			InetAddress target = InetAddress.getByAddress(new byte[] {(byte) 192, 0, 2, 1});
			socket.connect(new InetSocketAddress(target, 9));
			InetAddress local = socket.getLocalAddress();
			return local.isAnyLocalAddress() ? null : NetworkInterface.getByInetAddress(local);
		} catch (java.io.IOException e) {
			log.debug("Network route probe failed: {}", e.getMessage());
			return null;
		}
	}

}
