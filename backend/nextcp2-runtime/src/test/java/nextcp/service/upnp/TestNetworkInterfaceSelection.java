package nextcp.service.upnp;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import nextcp.service.upnp.Nextcp2NetworkAddressFactory.InterfaceCandidate;

class TestNetworkInterfaceSelection {

	private InterfaceCandidate candidate(boolean route, boolean virtual, boolean pointToPoint) {
		return new InterfaceCandidate(null, route, virtual, pointToPoint);
	}

	@Test
	void choosesRouteOverEarlierInterfaces() {
		InterfaceCandidate route = candidate(true, false, false);
		assertSame(route, Nextcp2NetworkAddressFactory.chooseInterface(List.of(candidate(false, true, false), candidate(false, false, false), route)));
	}

	@Test
	void doesNotPreferPointToPointRouteToLan() {
		InterfaceCandidate lan = candidate(false, false, false);
		assertSame(lan, Nextcp2NetworkAddressFactory.chooseInterface(List.of(candidate(true, false, true), lan)));
	}

	@Test
	void fallsBackToRegularThenVirtualThenPointToPoint() {
		InterfaceCandidate regular = candidate(false, false, false);
		InterfaceCandidate virtual = candidate(false, true, false);
		InterfaceCandidate pointToPoint = candidate(false, false, true);
		assertSame(regular, Nextcp2NetworkAddressFactory.chooseInterface(List.of(pointToPoint, virtual, regular)));
		assertSame(virtual, Nextcp2NetworkAddressFactory.chooseInterface(List.of(pointToPoint, virtual)));
		assertSame(pointToPoint, Nextcp2NetworkAddressFactory.chooseInterface(List.of(pointToPoint)));
		assertNull(Nextcp2NetworkAddressFactory.chooseInterface(List.of()));
	}

	@Test
	void recognisesDockerAndVirtualInterfaces() {
		assertTrue(Nextcp2NetworkAddressFactory.isVirtualInterface("docker0", "docker0", false));
		assertTrue(Nextcp2NetworkAddressFactory.isVirtualInterface("br-abcd", "br-abcd", false));
		assertTrue(Nextcp2NetworkAddressFactory.isVirtualInterface("veth1234", "veth1234", false));
		assertTrue(Nextcp2NetworkAddressFactory.isVirtualInterface("eth0", "Virtual adapter", false));
		assertFalse(Nextcp2NetworkAddressFactory.isVirtualInterface("enp1s0", "enp1s0", false));
	}
}
