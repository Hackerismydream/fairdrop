package fairdrop.spike;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=127.0.0.1")
class McpHttpTest {
    @LocalServerPort int port;
    @Autowired DropSpike spike;

    @Test
    void clientDiscoversSingleToolAndReceivesReceiptOnlyForKnownDrop() {
        var transport = HttpClientStreamableHttpTransport.builder("http://127.0.0.1:" + port).endpoint("/mcp").build();
        try (var client = McpClient.sync(transport).build()) {
            client.initialize();
            assertThat(client.listTools().tools()).extracting(McpSchema.Tool::name).containsExactly("get_drop_status");
            var missing = client.callTool(new McpSchema.CallToolRequest("get_drop_status", Map.of("dropId", "unknown")));
            assertThat(missing.isError()).isTrue();
            var found = client.callTool(new McpSchema.CallToolRequest("get_drop_status", Map.of("dropId", "D-42")));
            assertThat(found.content()).singleElement().isInstanceOfSatisfying(McpSchema.TextContent.class,
                    text -> assertThat(text.text()).isEqualTo("D-42 REGISTRATION_OPEN " + spike.receipt));
            assertThat(spike.calls.get()).isOne();
        }
    }
}
