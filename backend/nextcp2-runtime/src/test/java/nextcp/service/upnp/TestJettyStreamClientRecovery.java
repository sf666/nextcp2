package nextcp.service.upnp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.jupnp.model.message.StreamRequestMessage;
import org.jupnp.model.message.UpnpRequest;
import org.jupnp.model.message.header.SoapActionHeader;
import org.jupnp.model.message.header.UpnpHeader;
import org.jupnp.model.types.SoapActionType;
import org.jupnp.model.types.UDAServiceType;
import org.jupnp.transport.impl.jetty.StreamClientConfigurationImpl;
import org.junit.jupiter.api.Test;

class TestJettyStreamClientRecovery {

	@Test
	void avTransportCommandReachesRecoveredRendererAfterFailedStatusPolls() throws Exception {
		AtomicBoolean responding = new AtomicBoolean();
		AtomicInteger playbackCommands = new AtomicInteger();
		HttpServer renderer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		renderer.createContext("/control", exchange -> {
			try (exchange) {
				exchange.getRequestBody().readAllBytes();
				if (exchange.getRequestHeaders().getFirst("SOAPACTION").endsWith("#Play\"")) {
					playbackCommands.incrementAndGet();
				}
				if (responding.get()) {
					exchange.sendResponseHeaders(200, -1);
				}
			}
		});
		renderer.start();
		try (var executor = Executors.newCachedThreadPool()) {
			var client = new JettyStreamClientImpl(new StreamClientConfigurationImpl(executor, 3, 0, 600, 2));
			try {
				URI control = URI.create("http://127.0.0.1:" + renderer.getAddress().getPort() + "/control");
				for (int i = 0; i < 2; i++) {
					assertNull(client.sendRequest(action(control, "AVTransport", "GetTransportInfo")));
					assertNull(client.sendRequest(action(control, "ContentDirectory", "Browse")));
				}

				responding.set(true);
				assertNull(client.sendRequest(action(control, "ContentDirectory", "Browse")),
						"Other services still use jUPnP's cooldown");
				var response = client.sendRequest(action(control, "AVTransport", "Play"));
				assertNotNull(response, "A new command should reach the recovered renderer on the same URI");
				assertEquals(200, response.getOperation().getStatusCode());
				assertEquals(1, playbackCommands.get());
				assertNotNull(client.sendRequest(action(control, "AVTransport", "GetTransportInfo")));
			} finally {
				client.stop();
			}
		} finally {
			renderer.stop(0);
		}
	}

	private static StreamRequestMessage action(URI control, String service, String action) {
		var request = new StreamRequestMessage(UpnpRequest.Method.POST, control, "<test/>");
		var type = new SoapActionType(new UDAServiceType(service, 1), action);
		request.getHeaders().add(UpnpHeader.Type.SOAPACTION, new SoapActionHeader(type));
		return request;
	}
}
