package org.gridsuite.securityanalysis.server.service;

import com.powsybl.loadflow.LoadFlowParameters;
import com.powsybl.openloadflow.OpenLoadFlowParameters;
import org.gridsuite.computation.dto.loadflow.PreparedLoadFlowParameters;
import org.gridsuite.securityanalysis.server.RestClientConfig;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class LoadFlowServiceTest {
    @Test
    void requestsAndReadsPreparedProviderParametersForNativeRuns() throws Exception {
        UUID parametersUuid = UUID.randomUUID();
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClientConfig config = new RestClientConfig();
        LoadFlowService service = new LoadFlowService("http://loadflow-server", config.restClient(builder));
        LoadFlowParameters parameters = new LoadFlowParameters();
        OpenLoadFlowParameters.create(parameters).setPlausibleActivePowerLimit(5000.0);
        String response = config.objectMapper().writeValueAsString(new PreparedLoadFlowParameters("OpenLoadFlow", parameters));
        server.expect(requestTo("http://loadflow-server/v1/parameters/" + parametersUuid + "/prepared?provider=OpenLoadFlow&usePlatformDefaults=false"))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));

        PreparedLoadFlowParameters prepared = service.getLoadFlowParameters(parametersUuid, "OpenLoadFlow", false);

        assertEquals("OpenLoadFlow", prepared.provider());
        assertEquals(5000.0, prepared.parameters().getExtension(OpenLoadFlowParameters.class).getPlausibleActivePowerLimit());
        server.verify();
    }
}
