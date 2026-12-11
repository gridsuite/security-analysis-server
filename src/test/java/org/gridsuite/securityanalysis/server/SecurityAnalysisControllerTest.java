/**
 * Copyright (c) 2020, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */
package org.gridsuite.securityanalysis.server;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.powsybl.commons.report.ReportNode;
import com.powsybl.contingency.Contingency;
import com.powsybl.contingency.violations.LimitViolationType;
import com.powsybl.iidm.network.*;
import com.powsybl.iidm.network.test.EurostagTutorialExample1Factory;
import com.powsybl.loadflow.LoadFlowParameters;
import com.powsybl.loadflow.LoadFlowResult;
import com.powsybl.network.store.client.NetworkStoreService;
import com.powsybl.network.store.client.PreloadingStrategy;
import com.powsybl.network.store.iidm.impl.NetworkFactoryImpl;
import com.powsybl.security.SecurityAnalysis;
import com.powsybl.security.SecurityAnalysisParameters;
import com.powsybl.security.SecurityAnalysisProvider;
import com.powsybl.security.SecurityAnalysisResult;
import io.hypersistence.utils.jdbc.validator.SQLStatementCountValidator;
import org.assertj.core.api.Assertions;
import org.gridsuite.computation.dto.GlobalFilter;
import org.gridsuite.computation.dto.ResourceFilterDTO;
import org.gridsuite.computation.dto.securityanalysis.EnrichedSecurityAnalysisResultDTO;
import org.gridsuite.computation.dto.securityanalysis.LimitViolationEnrichmentDTO;
import org.gridsuite.computation.service.AbstractFilterService;
import org.gridsuite.computation.service.ReportService;
import org.gridsuite.computation.service.UuidGeneratorService;
import org.gridsuite.computation.utils.ComputationResultUtils;
import org.gridsuite.computation.utils.SecurityAnalysisEnricher;
import org.gridsuite.computation.utils.SpecificationUtils;
import org.gridsuite.securityanalysis.server.dto.*;
import org.gridsuite.securityanalysis.server.entities.AbstractLimitViolationEntity;
import org.gridsuite.securityanalysis.server.entities.ConnectivityResultEmbeddable;
import org.gridsuite.securityanalysis.server.entities.ContingencyEntity;
import org.gridsuite.securityanalysis.server.entities.SubjectLimitViolationEntity;
import org.gridsuite.securityanalysis.server.repositories.SubjectLimitViolationRepository;
import org.gridsuite.securityanalysis.server.service.ActionsService;
import org.gridsuite.securityanalysis.server.service.LoadFlowService;
import org.gridsuite.securityanalysis.server.service.SecurityAnalysisResultService;
import org.gridsuite.securityanalysis.server.service.SecurityAnalysisWorkerService;
import org.gridsuite.securityanalysis.server.util.ContextConfigurationWithTestChannel;
import org.gridsuite.securityanalysis.server.util.CsvExportUtils;
import org.gridsuite.securityanalysis.server.util.MatcherJson;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockitoAnnotations;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.stream.binder.test.OutputDestination;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.messaging.Message;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.util.StreamUtils;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static com.powsybl.network.store.model.NetworkStoreApi.VERSION;
import static org.gridsuite.computation.service.NotificationService.*;
import static org.gridsuite.securityanalysis.server.SecurityAnalysisProviderMock.*;
import static org.gridsuite.securityanalysis.server.service.SecurityAnalysisService.COMPUTATION_TYPE;
import static org.gridsuite.securityanalysis.server.util.CsvExportUtils.csvRowsToZippedCsv;
import static org.gridsuite.securityanalysis.server.util.DatabaseQueryUtils.assertRequestsCount;
import static org.gridsuite.securityanalysis.server.util.TestUtils.readLinesFromFilePath;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_OCTET_STREAM_VALUE;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * @author Geoffroy Jamgotchian <geoffroy.jamgotchian at rte-france.com>
 */

@AutoConfigureMockMvc
@SpringBootTest
@ContextConfigurationWithTestChannel
class SecurityAnalysisControllerTest {
    private static final Logger LOGGER = LoggerFactory.getLogger(SecurityAnalysisControllerTest.class);

    private static final UUID NETWORK_UUID = UUID.fromString("7928181c-7977-4592-ba19-88027e4254e4");
    private static final UUID NETWORK_STOP_UUID = UUID.fromString("7928181c-7977-4592-ba19-88027e4254e6");
    private static final UUID RESULT_UUID = UUID.fromString("0c8de370-3e6c-4d72-b292-d355a97e0d5d");
    private static final UUID REPORT_UUID = UUID.fromString("0c4de370-3e6a-4d72-b292-d355a97e0d53");
    private static final UUID OTHER_RESULT_UUID = UUID.fromString("0c8de370-3e6c-4d72-b292-d355a97e0d5a");
    private static final UUID LIST_FILTER_ID = UUID.fromString("762b72a8-8c0f-11ed-a1eb-0242ac120003");
    private static final String USER_ID = "testUserId";

    private static final int TIMEOUT = 1000;

    @Autowired
    private OutputDestination output;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private NetworkStoreService networkStoreService;

    @MockitoBean
    private ActionsService actionsService;

    @MockitoBean
    private ReportService reportService;

    @Autowired
    private LoadFlowService loadFlowService;

    @MockitoBean
    private UuidGeneratorService uuidGeneratorService;

    @Autowired
    private AbstractFilterService filterService;

    @Autowired
    private SecurityAnalysisWorkerService workerService;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private SubjectLimitViolationRepository subjectLimitViolationRepository;

    @MockitoSpyBean
    private SecurityAnalysisResultService securityAnalysisResultService;

    private static final Map<String, String> ENUM_TRANSLATIONS_EN = Map.of(
        "ONE", "Side 1",
        "TWO", "Side 2",
        "CURRENT", "Current",
        "HIGH_VOLTAGE", "High voltage",
        "FAILED", "Failed",
        "CONVERGED", "Converged",
        "permanent", "IST"
    );

    private static final Map<String, String> ENUM_TRANSLATIONS_FR = Map.of(
        "ONE", "Côté 1",
        "TWO", "Côté 2",
        "CURRENT", "Intensité",
        "HIGH_VOLTAGE", "Tension haute",
        "FAILED", "Echec",
        "CONVERGED", "Convergence",
        "permanent", "IST"
    );

    @BeforeEach
    void setUp() throws Exception {
        WireMockServer wireMockServer = new WireMockServer(wireMockConfig().dynamicPort());
        wireMockServer.start();

        MockitoAnnotations.initMocks(this);
        ReflectionTestUtils.setField(filterService, "filterServerBaseUri", wireMockServer.baseUrl());
        // network store service mocking
        Network network = EurostagTutorialExample1Factory.create(new NetworkFactoryImpl());
        network.getVariantManager().cloneVariant(VariantManagerConstants.INITIAL_VARIANT_ID, VARIANT_1_ID);
        network.getVariantManager().cloneVariant(VariantManagerConstants.INITIAL_VARIANT_ID, VARIANT_2_ID);
        network.getVariantManager().cloneVariant(VariantManagerConstants.INITIAL_VARIANT_ID, VARIANT_3_ID);

        given(networkStoreService.getNetwork(NETWORK_UUID, PreloadingStrategy.ALL_COLLECTIONS_NEEDED_FOR_BUS_VIEW)).willReturn(network);
        given(actionsService.getContingencyList(any(), any(), any())).willReturn(List.of(new ContingencyInfos(new Contingency("contingency"))));

        when(networkStoreService.getNetwork(NETWORK_STOP_UUID, PreloadingStrategy.ALL_COLLECTIONS_NEEDED_FOR_BUS_VIEW)).thenAnswer(invocation -> {
            //Needed so the stop call doesn't arrive too late
            Network network1 = new NetworkFactoryImpl().createNetwork("other", "test");
            network1.getVariantManager().cloneVariant(VariantManagerConstants.INITIAL_VARIANT_ID, VARIANT_TO_STOP_ID);
            return network1;
        });

        // UUID service mocking to always generate the same result UUID
        given(uuidGeneratorService.generate()).willReturn(RESULT_UUID);

        doNothing().when(reportService).sendReport(any(UUID.class), any(ReportNode.class));

        // SecurityAnalysis.Runner constructor is private..
        Constructor<SecurityAnalysis.Runner> constructor = SecurityAnalysis.Runner.class.getDeclaredConstructor(SecurityAnalysisProvider.class);
        constructor.setAccessible(true);
        SecurityAnalysis.Runner runner = constructor.newInstance(new SecurityAnalysisProviderMock());
        // mock the powsybl security analysis
        workerService.setSecurityAnalysisFactorySupplier(provider -> runner);

        // mock loadFlow parameters
        loadFlowService.setLoadFlowServiceBaseUri(wireMockServer.baseUrl());
        LoadFlowParametersValues loadFlowParametersValues = LoadFlowParametersValues.builder()
            .commonParameters(LoadFlowParameters.load())
            .specificParameters(Map.of("reactiveRangeCheckMode", "TARGET_P", "plausibleActivePowerLimit", "5000.0"))
            .build();
        wireMockServer.stubFor(WireMock.get(WireMock.urlMatching("/v1/parameters/.*/values\\?provider=.*"))
            .willReturn(WireMock.ok().withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE).withBody(mapper.writeValueAsString(loadFlowParametersValues))));

        wireMockServer.stubFor(WireMock.get(WireMock.urlMatching("/v1/filters/metadata\\?ids=" + LIST_FILTER_ID))
                .willReturn(WireMock.ok()
                        .withBody(mapper.writeValueAsString(List.of()))
                        .withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE))).getId();
        // purge messages
        while (output.receive(1000, "sa.result") != null) {
        }
        // purge messages
        while (output.receive(1000, "sa.run") != null) {
        }
        while (output.receive(1000, "sa.cancel") != null) {
        }
        while (output.receive(1000, "sa.stopped") != null) {
        }
        while (output.receive(1000, "sa.failed") != null) {
        }
    }

    // added for testStatus can return null, after runTest
    @AfterEach
    void tearDown() throws Exception {
        mockMvc.perform(delete("/" + VERSION + "/supervision/results"))
                .andExpect(status().isOk());
    }

    private void simpleRunRequest(SecurityAnalysisParametersInfos lfParams) throws Exception {
        MvcResult mvcResult = mockMvc.perform(post("/" + VERSION + "/networks/" + NETWORK_UUID + "/run?reportType=SecurityAnalysis&variantId=" + VARIANT_3_ID + "&loadFlowParametersUuid="
                + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .header(HEADER_USER_ID, USER_ID)
                .content(mapper.writeValueAsString(lfParams)))
                .andExpectAll(
                    status().isOk(),
                    content().contentType(MediaType.APPLICATION_JSON)).andReturn();
        String resultAsString = mvcResult.getResponse().getContentAsString();
        SecurityAnalysisResult securityAnalysisResult = mapper.readValue(resultAsString, SecurityAnalysisResult.class);

        assertThat(RESULT_VARIANT, new MatcherJson<>(mapper, securityAnalysisResult));
    }

    @Test
    void runTestWithLFParams() throws Exception {
        // run with some empty params
        simpleRunRequest(SecurityAnalysisParametersInfos.builder().build());
        // with default LFParams
        simpleRunRequest(SecurityAnalysisParametersInfos.builder()
                .parameters(SecurityAnalysisParameters.load())
                .build());
        // with 2 specific LFParams
        simpleRunRequest(SecurityAnalysisParametersInfos.builder()
                .parameters(SecurityAnalysisParameters.load())
                .loadFlowSpecificParameters(Map.of("reactiveRangeCheckMode", "TARGET_P", "plausibleActivePowerLimit", "4000.0"))
                .build());
    }

    @Test
    void runTest() throws Exception {
        MvcResult mvcResult;
        String resultAsString;

        // run with specific variant
        mvcResult = mockMvc.perform(post("/" + VERSION + "/networks/" + NETWORK_UUID + "/run?reportType=SecurityAnalysis&variantId=" + VARIANT_3_ID + "&provider=OpenLoadFlow"
                + "&loadFlowParametersUuid=" + UUID.randomUUID())
                .header(HEADER_USER_ID, USER_ID)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpectAll(
                    status().isOk(),
                    content().contentType(MediaType.APPLICATION_JSON)
                ).andReturn();

        resultAsString = mvcResult.getResponse().getContentAsString();
        SecurityAnalysisResult securityAnalysisResult = mapper.readValue(resultAsString, SecurityAnalysisResult.class);
        assertThat(RESULT_VARIANT, new MatcherJson<>(mapper, securityAnalysisResult));

        // run with implicit initial variant
        mvcResult = mockMvc.perform(post("/" + VERSION + "/networks/" + NETWORK_UUID + "/run?reportType=SecurityAnalysis&loadFlowParametersUuid=" + UUID.randomUUID())
           .header(HEADER_USER_ID, USER_ID)
                        .contentType(MediaType.APPLICATION_JSON))
           .andExpectAll(
               status().isOk(),
               content().contentType(MediaType.APPLICATION_JSON)
           ).andReturn();

        resultAsString = mvcResult.getResponse().getContentAsString();
        securityAnalysisResult = mapper.readValue(resultAsString, SecurityAnalysisResult.class);
        assertThat(RESULT, new MatcherJson<>(mapper, securityAnalysisResult));
    }

    @Test
    void runAndSaveTest() throws Exception {
        MvcResult mvcResult;
        String resultAsString;

        SQLStatementCountValidator.reset();
        mvcResult = mockMvc.perform(post("/" + VERSION + "/networks/" + NETWORK_UUID + "/run-and-save?reportType=SecurityAnalysis&receiver=me&variantId=" + VARIANT_2_ID + "&provider=OpenLoadFlow"
                + "&loadFlowParametersUuid=" + UUID.randomUUID())
                .header(HEADER_USER_ID, USER_ID)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpectAll(
                    status().isOk(),
                    content().contentType(MediaType.APPLICATION_JSON)
                ).andReturn();
        // * inserts
        // security_analysis_result
        // contingency
        // contingency_limit_violation
        // pre_contingency_limit_violation
        // subject_limit_violation
        // contingency_entity_contingency_elements

        // * updates
        // contingency_limit_violation
        // pre_contingency_limit_violation
        // security_analysis_result
        // TODO remove those useless updates if everything is well done !
        assertRequestsCount(2, 6, 3, 0);

        resultAsString = mvcResult.getResponse().getContentAsString();
        UUID resultUuid = mapper.readValue(resultAsString, UUID.class);
        assertEquals(RESULT_UUID, resultUuid);

        Message<byte[]> resultMessage = output.receive(TIMEOUT, "sa.result");
        assertEquals(RESULT_UUID.toString(), resultMessage.getHeaders().get("resultUuid"));
        assertEquals("me", resultMessage.getHeaders().get("receiver"));

        mockMvc.perform(get("/" + VERSION + "/results/" + RESULT_UUID + "/n-result"))
                .andExpectAll(
                        status().isOk(),
                        content().contentType(MediaType.APPLICATION_JSON));

        assertFiltredResultN();
        checkNResultEnumFilters(RESULT_UUID);

        mockMvc.perform(get("/" + VERSION + "/results/" + RESULT_UUID + "/nmk-contingencies-result/paged"))
                .andExpectAll(
                        status().isOk(),
                        content().contentType(MediaType.APPLICATION_JSON));
        assertFiltredResultNmkContingencies();
        mockMvc.perform(get("/" + VERSION + "/results/" + RESULT_UUID + "/nmk-constraints-result/paged"))
                .andExpectAll(
                        status().isOk(),
                        content().contentType(MediaType.APPLICATION_JSON));
        assertFiltredResultNmkConstraints();
        mockMvc.perform(get("/" + VERSION + "/results/" + RESULT_UUID + "/nmk-cut-off-power-result/paged"))
                .andExpectAll(
                        status().isOk(),
                        content().contentType(MediaType.APPLICATION_JSON));
        assertFiltredResultNmkCutOffPowerConstraints();
        checkNmKResultEnumFilters(RESULT_UUID);

        // should throw not found if result does not exist
        assertResultNotFound(OTHER_RESULT_UUID);

        String resultsCount = mockMvc.perform(get("/" + VERSION + "/supervision/results-count")).andReturn().getResponse().getContentAsString();
        assertNotEquals("0", resultsCount);
        mockMvc.perform(delete("/" + VERSION + "/results")).andExpect(status().isBadRequest());
        mockMvc.perform(delete("/" + VERSION + "/results").queryParam("resultsUuids", "")).andExpect(status().isOk());
        mockMvc.perform(get("/" + VERSION + "/supervision/results-count")).andExpect(content().string(resultsCount));

        // test one result deletion
        mockMvc.perform(delete("/" + VERSION + "/results").queryParam("resultsUuids", RESULT_UUID.toString()))
                .andExpect(status().isOk());

        assertResultNotFound(RESULT_UUID);
    }

    @Test
    void testDeterministicResults() throws Exception {
        MvcResult mvcResult;
        String resultAsString;
        SQLStatementCountValidator.reset();
        mvcResult = mockMvc.perform(post("/" + VERSION + "/networks/" + NETWORK_UUID + "/run-and-save?reportType=SecurityAnalysis&receiver=me&variantId=" + VARIANT_2_ID + "&provider=OpenLoadFlow"
                + "&loadFlowParametersUuid=" + UUID.randomUUID())
                        .header(HEADER_USER_ID, USER_ID)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpectAll(
                        content().contentType(MediaType.APPLICATION_JSON),
                        status().isOk()
                ).andReturn();

        assertRequestsCount(2, 6, 3, 0);

        resultAsString = mvcResult.getResponse().getContentAsString();
        UUID resultUuid = mapper.readValue(resultAsString, UUID.class);
        assertEquals(RESULT_UUID, resultUuid);

        Message<byte[]> resultMessage = output.receive(TIMEOUT, "sa.result");
        assertEquals(RESULT_UUID.toString(), resultMessage.getHeaders().get("resultUuid"));
        assertEquals("me", resultMessage.getHeaders().get("receiver"));

        mockMvc.perform(get("/" + VERSION + "/results/" + RESULT_UUID + "/n-result"))
                .andExpectAll(
                        status().isOk(),
                        content().contentType(MediaType.APPLICATION_JSON));

        assertFiltredResultN();

        var res = mockMvc.perform(get("/" + VERSION + "/results/" + RESULT_UUID + "/nmk-constraints-result/paged"))
                .andExpectAll(
                        status().isOk(),
                        content().contentType(MediaType.APPLICATION_JSON))
                .andReturn().getResponse().getContentAsString();
        assertFiltredResultNmkConstraints();
        JsonNode resultsPageNode0 = mapper.readTree(res);
        ObjectReader faultResultsReader = mapper.readerFor(new TypeReference<List<SubjectLimitViolationResultDTO>>() { });
        List<SubjectLimitViolationResultDTO> subjectLimitViolationResultDTOS = faultResultsReader.readValue(resultsPageNode0.get("content"));
        List<String> result = subjectLimitViolationResultDTOS.stream().map(SubjectLimitViolationResultDTO::getSubjectId).toList();
        List<String> expectedResultInOrder = subjectLimitViolationRepository.findAll().stream().sorted(Comparator.comparing(o -> o.getId().toString())).map(
                SubjectLimitViolationEntity::getSubjectId).toList();
        assertEquals(expectedResultInOrder, result);

        //test with a sorted paged request
        res = mockMvc.perform(get("/" + VERSION + "/results/" + RESULT_UUID + "/nmk-constraints-result/paged")
                        .param("page", "0")
                        .param("size", "10")
                        .param("sort", "subjectId"))
                .andExpectAll(
                        status().isOk(),
                        content().contentType(MediaType.APPLICATION_JSON))
                .andReturn().getResponse().getContentAsString();
        assertFiltredResultNmkContingencies();
        resultsPageNode0 = mapper.readTree(res);
        faultResultsReader = mapper.readerFor(new TypeReference<List<SubjectLimitViolationResultDTO>>() { });
        subjectLimitViolationResultDTOS = faultResultsReader.readValue(resultsPageNode0.get("content"));
        result = subjectLimitViolationResultDTOS.stream().map(SubjectLimitViolationResultDTO::getSubjectId).toList();
        expectedResultInOrder = subjectLimitViolationRepository.findAll().stream().sorted(
                Comparator.comparing(SubjectLimitViolationEntity::getSubjectId).thenComparing(SubjectLimitViolationEntity::getId)).map(SubjectLimitViolationEntity::getSubjectId).toList();
        assertEquals(expectedResultInOrder, result);

        res = mockMvc.perform(get("/" + VERSION + "/results/" + RESULT_UUID + "/nmk-cut-off-power-result/paged")
                        .param("page", "0")
                        .param("size", "10")
                        .param("sort", "contingencyId"))
                .andExpectAll(
                        status().isOk(),
                        content().contentType(MediaType.APPLICATION_JSON))
                .andReturn().getResponse().getContentAsString();
        assertFiltredResultNmkCutOffPowerConstraints();
        resultsPageNode0 = mapper.readTree(res);
        ObjectReader cutOffReader = mapper.readerFor(new TypeReference<List<ContingencyCutOffPowerDTO>>() { });
        List<ContingencyCutOffPowerDTO> cutOffResults = cutOffReader.readValue(resultsPageNode0.get("content"));
        List<String> cutOffIds = cutOffResults.stream().map(ContingencyCutOffPowerDTO::contingencyId).toList();
        assertEquals(cutOffIds.stream().sorted().toList(), cutOffIds);
    }

    private static String buildFilterNUrl() throws JsonProcessingException {
        List<ResourceFilterDTO> filters = List.of(new ResourceFilterDTO(ResourceFilterDTO.DataType.TEXT, ResourceFilterDTO.Type.STARTS_WITH, "vl1",
                AbstractLimitViolationEntity.Fields.subjectLimitViolation + SpecificationUtils.FIELD_SEPARATOR + SubjectLimitViolationEntity.Fields.subjectId),
            new ResourceFilterDTO(ResourceFilterDTO.DataType.TEXT, ResourceFilterDTO.Type.EQUALS, new String[]{"HIGH_VOLTAGE"}, AbstractLimitViolationEntity.Fields.limitType),
            new ResourceFilterDTO(ResourceFilterDTO.DataType.NUMBER, ResourceFilterDTO.Type.GREATER_THAN_OR_EQUAL, "399", AbstractLimitViolationEntity.Fields.limit),
            new ResourceFilterDTO(ResourceFilterDTO.DataType.NUMBER, ResourceFilterDTO.Type.LESS_THAN_OR_EQUAL, "420", AbstractLimitViolationEntity.Fields.value),
            new ResourceFilterDTO(ResourceFilterDTO.DataType.NUMBER, ResourceFilterDTO.Type.NOT_EQUAL, "2", AbstractLimitViolationEntity.Fields.acceptableDuration),
            new ResourceFilterDTO(ResourceFilterDTO.DataType.NUMBER, ResourceFilterDTO.Type.EQUALS, "1", AbstractLimitViolationEntity.Fields.limitReduction)
        );
        GlobalFilter globalFilter = GlobalFilter.builder()
                .genericFilter(List.of(LIST_FILTER_ID))
                .voltageRanges(List.of(List.of(380, 420)))
                .countryCode(List.of(Country.FR))
                .build();
        String jsonFilters = new ObjectMapper().writeValueAsString(filters);
        String jsonGlobalFilters = new ObjectMapper().writeValueAsString(globalFilter);
        return "filters=" + URLEncoder.encode(jsonFilters, StandardCharsets.UTF_8) +
                "&globalFilters=" + URLEncoder.encode(jsonGlobalFilters, StandardCharsets.UTF_8) + "&networkUuid=" + NETWORK_UUID + "&variantId=" + "initialState";
    }

    private static String buildFilterNmkUrl() throws JsonProcessingException {
        List<ResourceFilterDTO> filters = List.of();
        GlobalFilter globalFilter = GlobalFilter.builder()
                .genericFilter(List.of(LIST_FILTER_ID))
                .voltageRanges(List.of(List.of(380, 420)))
                .countryCode(List.of(Country.FR))
                .build();
        String jsonFilters = new ObjectMapper().writeValueAsString(filters);
        String jsonGlobalFilters = new ObjectMapper().writeValueAsString(globalFilter);
        return "filters=" + URLEncoder.encode(jsonFilters, StandardCharsets.UTF_8) +
                "&globalFilters=" + URLEncoder.encode(jsonGlobalFilters, StandardCharsets.UTF_8) + "&networkUuid=" + NETWORK_UUID + "&variantId=" + "initialState";
    }

    private void assertFiltredResultN() throws Exception {
        Network network = mock(Network.class);
        VariantManager variantManager = mock(VariantManager.class);
        when(network.getVariantManager()).thenReturn(variantManager);
        doNothing().when(variantManager).setWorkingVariant(anyString());

        when(networkStoreService.getNetwork(NETWORK_UUID, PreloadingStrategy.COLLECTION)).thenReturn(network);

        // test - n-result endpoint
        MvcResult mvcResult = mockMvc.perform(get("/" + VERSION + "/results/" + RESULT_UUID + "/n-result?" + buildFilterNUrl()))
                .andExpectAll(status().isOk()).andReturn();
        String resultAsString = mvcResult.getResponse().getContentAsString();
        List<PreContingencyLimitViolationResultDTO> preContingencyResult = mapper.readValue(resultAsString, new TypeReference<>() { });
        assertEquals(1, preContingencyResult.size());
        assertEquals("vl1 (VLGEN_0, VLLOAD_0)", preContingencyResult.get(0).getLimitViolation().getLocationId());
    }

    private void assertFiltredResultNmkConstraints() throws Exception {
        Network network = mock(Network.class);
        VariantManager variantManager = mock(VariantManager.class);
        when(network.getVariantManager()).thenReturn(variantManager);
        doNothing().when(variantManager).setWorkingVariant(anyString());

        when(networkStoreService.getNetwork(NETWORK_UUID, PreloadingStrategy.COLLECTION)).thenReturn(network);

        // test - nmk-constraints-result/paged  endpoint
        MvcResult mvcResult = mockMvc.perform(get("/" + VERSION + "/results/" + RESULT_UUID + "/nmk-constraints-result/paged?" + buildFilterNmkUrl()))
                .andExpectAll(status().isOk()).andReturn();
        String resultAsString = mvcResult.getResponse().getContentAsString();
        assertNotNull(resultAsString);
    }

    private void assertFiltredResultNmkCutOffPowerConstraints() throws Exception {
        Network network = mock(Network.class);
        VariantManager variantManager = mock(VariantManager.class);
        when(network.getVariantManager()).thenReturn(variantManager);
        doNothing().when(variantManager).setWorkingVariant(anyString());

        when(networkStoreService.getNetwork(NETWORK_UUID, PreloadingStrategy.COLLECTION)).thenReturn(network);

        // test - nmk-cut-off-power-result/paged  endpoint
        MvcResult mvcResult = mockMvc.perform(get("/" + VERSION + "/results/" + RESULT_UUID + "/nmk-cut-off-power-result/paged?" + buildFilterNmkUrl()))
                .andExpectAll(status().isOk()).andReturn();
        String resultAsString = mvcResult.getResponse().getContentAsString();
        assertNotNull(resultAsString);
    }

    private void assertFiltredResultNmkContingencies() throws Exception {
        Network network = mock(Network.class);
        VariantManager variantManager = mock(VariantManager.class);
        when(network.getVariantManager()).thenReturn(variantManager);
        doNothing().when(variantManager).setWorkingVariant(anyString());

        when(networkStoreService.getNetwork(NETWORK_UUID, PreloadingStrategy.COLLECTION)).thenReturn(network);

        // test - nmk-contingencies-result/paged  endpoint
        MvcResult mvcResult = mockMvc.perform(get("/" + VERSION + "/results/" + RESULT_UUID + "/nmk-contingencies-result/paged?" + buildFilterNmkUrl()))
                .andExpectAll(status().isOk()).andReturn();
        String resultAsString = mvcResult.getResponse().getContentAsString();
        assertNotNull(resultAsString);
    }

    private void checkNResultEnumFilters(UUID resultUuid) throws Exception {
        MvcResult mvcResult = mockMvc.perform(get("/" + VERSION + "/results/" + resultUuid + "/n-result"))
            .andExpectAll(
                status().isOk(),
                content().contentType(MediaType.APPLICATION_JSON)).andReturn();

        List<PreContingencyLimitViolationResultDTO> nResults = mapper.readValue(mvcResult.getResponse().getContentAsString(), new TypeReference<>() { });
        verifynResultsLocationId(nResults);
        List<LimitViolationType> expectedLimitTypes = nResults.stream().map(result -> result.getLimitViolation().getLimitType()).distinct().toList();
        mvcResult = mockMvc.perform(get("/" + VERSION + "/results/{resultUuid}/n-limit-types", resultUuid))
            .andExpectAll(
                status().isOk(),
                content().contentType(MediaType.APPLICATION_JSON)
            ).andReturn();
        List<LimitViolationType> limitTypes = mapper.readValue(mvcResult.getResponse().getContentAsString(), new TypeReference<>() { });
        Assertions.assertThat(limitTypes).hasSameElementsAs(expectedLimitTypes);

        List<ThreeSides> expectedSides = nResults.stream().map(result -> result.getLimitViolation().getSide()).distinct().filter(Objects::nonNull).toList();
        mvcResult = mockMvc.perform(get("/" + VERSION + "/results/{resultUuid}/n-branch-sides", resultUuid))
            .andExpectAll(
                status().isOk(),
                content().contentType(MediaType.APPLICATION_JSON)
            ).andReturn();
        List<ThreeSides> sides = mapper.readValue(mvcResult.getResponse().getContentAsString(), new TypeReference<>() { });
        Assertions.assertThat(sides).hasSameElementsAs(expectedSides);
    }

    private void verifynResultsLocationId(List<PreContingencyLimitViolationResultDTO> nResults) {
        Assertions.assertThat(nResults.stream().map(preContingencyLimitViolationResultDTO -> preContingencyLimitViolationResultDTO.getLimitViolation().getLocationId()).toList()).hasSameElementsAs(
                Arrays.asList(null, "vl1 (VLGEN_0, VLLOAD_0)", null));
    }

    private void checkNmKResultEnumFilters(UUID resultUuid) throws Exception {
        // getting 100 elements here because we want to fetch all test datas to check fetched filters belongs to fetched results
        MvcResult mvcResult = mockMvc.perform(get("/" + VERSION + "/results/" + RESULT_UUID + "/nmk-contingencies-result/paged?size=100"))
            .andExpectAll(
                status().isOk(),
                content().contentType(MediaType.APPLICATION_JSON)).andReturn();
        // getting paged result as list
        JsonNode resultsJsonNode = mapper.readTree(mvcResult.getResponse().getContentAsString());
        ObjectReader resultsObjectReader = mapper.readerFor(new TypeReference<List<ContingencyResultDTO>>() { });
        List<ContingencyResultDTO> nmkResult = resultsObjectReader.readValue(resultsJsonNode.get("content"));
        verifyNmkContingrnciesResultLocationIds(nmkResult);
        List<LimitViolationType> expectedLimitTypes = nmkResult.stream().map(ContingencyResultDTO::getSubjectLimitViolations).flatMap(
                subjectLimitViolationDTOS -> subjectLimitViolationDTOS.stream().map(slm -> slm.getLimitViolation().getLimitType())).distinct().toList();
        mvcResult = mockMvc.perform(get("/" + VERSION + "/results/{resultUuid}/nmk-limit-types", resultUuid))
            .andExpectAll(
                status().isOk(),
                content().contentType(MediaType.APPLICATION_JSON)
            ).andReturn();
        List<LimitViolationType> limitTypes = mapper.readValue(mvcResult.getResponse().getContentAsString(), new TypeReference<>() { });
        Assertions.assertThat(limitTypes).hasSameElementsAs(expectedLimitTypes);

        List<ThreeSides> expectedSides = nmkResult.stream().map(ContingencyResultDTO::getSubjectLimitViolations).flatMap(
                subjectLimitViolationDTOS -> subjectLimitViolationDTOS.stream().map(slm -> slm.getLimitViolation().getSide())).filter(Objects::nonNull).distinct().toList();
        mvcResult = mockMvc.perform(get("/" + VERSION + "/results/{resultUuid}/nmk-branch-sides", resultUuid))
            .andExpectAll(
                status().isOk(),
                content().contentType(MediaType.APPLICATION_JSON)
            ).andReturn();
        List<ThreeSides> sides = mapper.readValue(mvcResult.getResponse().getContentAsString(), new TypeReference<>() { });
        Assertions.assertThat(sides).hasSameElementsAs(expectedSides);

        List<LoadFlowResult.ComponentResult.Status> expectedStatus = nmkResult.stream().map(result -> LoadFlowResult.ComponentResult.Status.valueOf(result.getContingency().getStatus())).distinct(
                ).toList();
        mvcResult = mockMvc.perform(get("/" + VERSION + "/results/{resultUuid}/nmk-computation-status", resultUuid))
            .andExpectAll(
                status().isOk(),
                content().contentType(MediaType.APPLICATION_JSON)
            ).andReturn();
        List<LoadFlowResult.ComponentResult.Status> status = mapper.readValue(mvcResult.getResponse().getContentAsString(), new TypeReference<>() { });
        Assertions.assertThat(status).hasSameElementsAs(expectedStatus);
    }

    private void verifyNmkContingrnciesResultLocationIds(List<ContingencyResultDTO> nmkResult) {
        List<String> locationIds = nmkResult.stream()
                .flatMap(result -> result.getSubjectLimitViolations().stream())
                .map(subjectLimitViolationDTO -> subjectLimitViolationDTO.getLimitViolation().getLocationId())
                .distinct()
                .toList();

        Assertions.assertThat(locationIds).hasSameElementsAs(Arrays.asList(null, "vl1 (VLGEN_0, VLLOAD_0)", "vl7"));
    }

    @Test
    void deleteResultsTest() throws Exception {
        MvcResult mvcResult;
        String resultAsString;

        mvcResult = mockMvc.perform(post("/" + VERSION + "/networks/" + NETWORK_UUID + "/run-and-save?reportType=SecurityAnalysis&loadFlowParametersUuid=" + UUID.randomUUID())
            .header(HEADER_USER_ID, USER_ID)
                        .contentType(MediaType.APPLICATION_JSON))
            .andExpectAll(
                status().isOk(),
                content().contentType(MediaType.APPLICATION_JSON)
            ).andReturn();

        resultAsString = mvcResult.getResponse().getContentAsString();
        UUID resultUuid = mapper.readValue(resultAsString, UUID.class);
        assertEquals(RESULT_UUID, resultUuid);

        output.receive(TIMEOUT, "sa.result");

        mockMvc.perform(delete("/" + VERSION + "/supervision/results"))
                .andExpect(status().isOk());

        assertResultNotFound(RESULT_UUID);
    }

    @Test
    void testStatus() throws Exception {
        MvcResult mvcResult;
        String resultAsString;

        // getting status when result does not exist
        mockMvc.perform(get("/" + VERSION + "/results/" + RESULT_UUID + "/status"))
            .andExpectAll(
                status().isOk(),
                content().string("")
            );

        // invalidating unexisting result
        mockMvc.perform(put("/" + VERSION + "/results/invalidate-status?resultUuid=" + RESULT_UUID))
                .andExpect(status().isOk());

        // checking status is updated anyway
        mvcResult = mockMvc.perform(get("/" + VERSION + "/results/" + RESULT_UUID + "/status"))
            .andExpect(status().isOk()).andReturn();

        resultAsString = mvcResult.getResponse().getContentAsString();
        SecurityAnalysisStatus securityAnalysisStatus = mapper.readValue(resultAsString, SecurityAnalysisStatus.class);
        assertEquals(SecurityAnalysisStatus.NOT_DONE, securityAnalysisStatus);

        // running computation to create result
        mvcResult = mockMvc.perform(post("/" + VERSION + "/networks/" + NETWORK_UUID + "/run-and-save?reportType=SecurityAnalysis&receiver=me&variantId=" + VARIANT_2_ID + "&provider=OpenLoadFlow"
                + "&loadFlowParametersUuid=" + UUID.randomUUID())
                .header(HEADER_USER_ID, USER_ID)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpectAll(
                    status().isOk(),
                    content().contentType(MediaType.APPLICATION_JSON)
                ).andReturn();

        resultAsString = mvcResult.getResponse().getContentAsString();
        UUID resultUuid = mapper.readValue(resultAsString, UUID.class);
        assertEquals(RESULT_UUID, resultUuid);

        Message<byte[]> resultMessage = output.receive(TIMEOUT, "sa.result");
        assertEquals(RESULT_UUID.toString(), resultMessage.getHeaders().get("resultUuid"));
        assertEquals("me", resultMessage.getHeaders().get("receiver"));

        // getting status of this result
        mvcResult = mockMvc.perform(get("/" + VERSION + "/results/" + RESULT_UUID + "/status"))
            .andExpect(status().isOk()).andReturn();

        resultAsString = mvcResult.getResponse().getContentAsString();
        securityAnalysisStatus = mapper.readValue(resultAsString, SecurityAnalysisStatus.class);
        assertEquals(SecurityAnalysisStatus.CONVERGED, securityAnalysisStatus);

        // invalidating existing result
        mockMvc.perform(put("/" + VERSION + "/results/invalidate-status?resultUuid=" + RESULT_UUID))
            .andExpect(status().isOk());

        // checking invalidated status
        mvcResult = mockMvc.perform(get("/" + VERSION + "/results/" + RESULT_UUID + "/status"))
            .andExpect(status().isOk()).andReturn();

        resultAsString = mvcResult.getResponse().getContentAsString();
        securityAnalysisStatus = mapper.readValue(resultAsString, SecurityAnalysisStatus.class);
        assertEquals(SecurityAnalysisStatus.NOT_DONE, securityAnalysisStatus);
    }

    @Test
    @SuppressWarnings("checkstyle:LambdaBodyLength")
    void stopTest() throws Exception {
        countDownLatch = new CountDownLatch(1);
        when(securityAnalysisResultService.findStatus(RESULT_UUID)).thenReturn(SecurityAnalysisStatus.RUNNING);
        new Thread(() -> {
            try {
                MvcResult mvcResult;
                String resultAsString;

                mvcResult = mockMvc.perform(post("/" + VERSION + "/networks/" + NETWORK_STOP_UUID + "/run-and-save?reportType=SecurityAnalysis&receiver=me&variantId=" + VARIANT_TO_STOP_ID
                        + "&loadFlowParametersUuid=" + UUID.randomUUID())
                    .header(HEADER_USER_ID, USER_ID)
                        .contentType(MediaType.APPLICATION_JSON))
                    .andExpectAll(
                        status().isOk(),
                        content().contentType(MediaType.APPLICATION_JSON)
                    ).andReturn();

                resultAsString = mvcResult.getResponse().getContentAsString();
                UUID resultUuid = mapper.readValue(resultAsString, UUID.class);
                assertEquals(RESULT_UUID, resultUuid);
            } catch (Exception e) {
                throw new RuntimeException(e.getMessage());
            }
        }).start();

        // wait for security analysis to actually run before trying to stop it
        countDownLatch.await();

        mockMvc.perform(put("/" + VERSION + "/results/" + RESULT_UUID + "/stop" + "?receiver=me")
                        .header(HEADER_USER_ID, USER_ID))
                .andExpect(status().isOk());

        Message<byte[]> message = output.receive(TIMEOUT * 3, "sa.stopped");
        assertEquals(RESULT_UUID.toString(), message.getHeaders().get("resultUuid"));
        assertEquals("me", message.getHeaders().get("receiver"));
        assertEquals(getCancelMessage(COMPUTATION_TYPE), message.getHeaders().get("message"));
    }

    @Test
    void testStopAndFail() throws Exception {
        UUID randomUuid = UUID.randomUUID();
        when(securityAnalysisResultService.findStatus(randomUuid)).thenReturn(SecurityAnalysisStatus.RUNNING);
        mockMvc.perform(put("/" + VERSION + "/results/" + randomUuid + "/stop" + "?receiver=me")
                        .header(HEADER_USER_ID, USER_ID))
                .andExpect(status().isOk());

        Message<byte[]> message = output.receive(TIMEOUT * 3, "sa.cancelfailed");
        assertEquals(randomUuid.toString(), message.getHeaders().get("resultUuid"));
        assertEquals("me", message.getHeaders().get("receiver"));
        assertEquals(getCancelFailedMessage(COMPUTATION_TYPE), message.getHeaders().get("message"));
    }

    @Test
    void runWithReportTest() throws Exception {
        MvcResult mvcResult;
        String resultAsString;

        mvcResult = mockMvc.perform(post("/" + VERSION + "/networks/" + NETWORK_UUID + "/run?reportType=SecurityAnalysis&provider=testProvider" + "&reportUuid=" + REPORT_UUID + "&reporterId="
                + UUID.randomUUID() + "&loadFlowParametersUuid=" + UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
                .header(HEADER_USER_ID, USER_ID)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpectAll(
                    status().isOk(),
                    content().contentType(MediaType.APPLICATION_JSON))
                    .andReturn();

        resultAsString = mvcResult.getResponse().getContentAsString();
        SecurityAnalysisResult securityAnalysisResult = mapper.readValue(resultAsString, SecurityAnalysisResult.class);
        assertThat(RESULT, new MatcherJson<>(mapper, securityAnalysisResult));
    }

    @Test
    void getProvidersTest() throws Exception {
        MvcResult mvcResult;
        String resultAsString;

        mvcResult = mockMvc.perform(get("/" + VERSION + "/providers"))
                .andExpectAll(
                    status().isOk(),
                    content().contentType(MediaType.APPLICATION_JSON)
                ).andReturn();

        resultAsString = mvcResult.getResponse().getContentAsString();
        List<String> providers = mapper.readValue(resultAsString, new TypeReference<>() { });
        assertEquals(List.of("DynaFlow", "OpenLoadFlow"), providers);
    }

    @Test
    void getDefaultProviderTest() throws Exception {
        mockMvc.perform(get("/" + VERSION + "/default-provider"))
            .andExpectAll(
                status().isOk(),
                content().contentType(new MediaType(MediaType.TEXT_PLAIN, StandardCharsets.UTF_8)),
                content().string("OpenLoadFlow")
            );
    }

    @Test
    void saveResultTest() throws Exception {
        UUID resultUuid = UUID.randomUUID();
        SecurityAnalysisResult securityAnalysisResult = SecurityAnalysisProviderMock.RESULT;
        var violation = securityAnalysisResult.getPreContingencyResult().getLimitViolationsResult().getLimitViolations().get(0);
        LimitViolationEnrichmentDTO enrichedLimitViolationDTO = LimitViolationEnrichmentDTO.builder()
            .loading(ComputationResultUtils.computeLoading(violation, violation.getLimit()))
            .patlLimit(123.45)
            .patlLoading(80.0)
            .nextLimitName("TATL")
            .locationId("LocationEnriched")
            .acceptableDuration(3600)
            .upcomingAcceptableDuration(ComputationResultUtils.calculateUpcomingOverloadDuration(violation))
            .build();
        EnrichedSecurityAnalysisResultDTO defaultEnrichment = SecurityAnalysisEnricher.enrich(securityAnalysisResult, SecurityAnalysisProviderMock.getNetwork());
        List<LimitViolationEnrichmentDTO> preContingencyEnrichment = new ArrayList<>(defaultEnrichment.getPreContingencyEnrichment());
        preContingencyEnrichment.set(0, enrichedLimitViolationDTO);
        EnrichedSecurityAnalysisResultDTO enrichedResult = EnrichedSecurityAnalysisResultDTO.builder()
            .result(securityAnalysisResult)
            .preContingencyEnrichment(preContingencyEnrichment)
            .postContingencyEnrichment(defaultEnrichment.getPostContingencyEnrichment())
            .build();
        doNothing().when(securityAnalysisResultService).insert(eq(resultUuid), any(EnrichedSecurityAnalysisResultDTO.class), eq(SecurityAnalysisStatus.CONVERGED));

        mockMvc.perform(post("/" + VERSION + "/results/" + resultUuid)
            .contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsString(enrichedResult)))
            .andExpect(status().isOk());

        ArgumentCaptor<EnrichedSecurityAnalysisResultDTO> captor = ArgumentCaptor.forClass(EnrichedSecurityAnalysisResultDTO.class);
        verify(securityAnalysisResultService, times(1)).insert(eq(resultUuid), captor.capture(), eq(SecurityAnalysisStatus.CONVERGED));
        Assertions.assertThat(captor.getValue().getResult())
            .usingRecursiveComparison()
            // this field is not well serialized/deserialized - since it's deprecated / not used, we ignore it here
            .ignoringFieldsMatchingRegexes(".*\\.limitViolationsResult\\.computationOk")
            // this field is set by default to empty string in LimitViolation class, it is treated as null when serializing/deserializing
            // so, we ignore it here
            .ignoringFieldsMatchingRegexes(".*operationalLimitsGroupId")
            // NaN values don't serialize/deserialize consistently, so we ignore this field
            .ignoringFieldsMatchingRegexes(".*\\.distributedActivePower")
            .isEqualTo(securityAnalysisResult);

        Assertions.assertThat(captor.getValue().getPreContingencyEnrichment().getFirst())
            .usingRecursiveComparison()
            .isEqualTo(enrichedLimitViolationDTO);
    }

    @Test
    void getNmKContingenciesResult() throws Exception {
        UUID resultUuid = UUID.randomUUID();

        List<ContingencyResultDTO> serviceResult = SecurityAnalysisProviderMock.RESULT_CONTINGENCIES;

        doReturn(serviceResult).when(securityAnalysisResultService).findNmKContingenciesResult(resultUuid);

        mockMvc.perform(get("/" + VERSION + "/results/" + resultUuid + "/nmk-contingencies-result")
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(content().json(mapper.writeValueAsString(serviceResult)));

        verify(securityAnalysisResultService, times(1))
            .findNmKContingenciesResult(resultUuid);
    }

    @Test
    void getNmKContingenciesResultNotFound() throws Exception {
        UUID resultUuid = UUID.randomUUID();

        doReturn(null).when(securityAnalysisResultService).findNmKContingenciesResult(resultUuid);

        mockMvc.perform(get("/" + VERSION + "/results/" + resultUuid + "/nmk-contingencies-result")
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isNotFound());

        verify(securityAnalysisResultService, times(1))
            .findNmKContingenciesResult(resultUuid);
    }

    @Test
    void getZippedCsvResults() throws Exception {
        // running computation to create some results
        MvcResult mvcResult = mockMvc.perform(post("/" + VERSION + "/networks/" + NETWORK_UUID + "/run-and-save?reportType=SecurityAnalysis&receiver=me&variantId=" + VARIANT_2_ID
                + "&provider=OpenLoadFlow" + "&loadFlowParametersUuid=" + UUID.randomUUID())
                .header(HEADER_USER_ID, USER_ID)
                .contentType(MediaType.APPLICATION_JSON))
            .andExpectAll(
                status().isOk(),
                content().contentType(MediaType.APPLICATION_JSON)
            ).andReturn();

        String resultAsString = mvcResult.getResponse().getContentAsString();
        UUID resultUuid = mapper.readValue(resultAsString, UUID.class);
        assertEquals(RESULT_UUID, resultUuid);

        Message<byte[]> resultMessage = output.receive(TIMEOUT, "sa.result");
        assertEquals(RESULT_UUID.toString(), resultMessage.getHeaders().get("resultUuid"));
        assertEquals("me", resultMessage.getHeaders().get("receiver"));

        checkAllZippedCsvResults();
        checkFiltersOnZippedCsvResults();
    }

    @Test
    void testNoContingency() throws Exception {
        given(actionsService.getContingencyList(any(), any(), any())).willReturn(List.of());
        MvcResult mvcResult = mockMvc.perform(post("/" + VERSION + "/networks/" + NETWORK_UUID + "/run?reportType=SecurityAnalysis&variantId=" + VARIANT_3_ID + "&loadFlowParametersUuid="
                + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HEADER_USER_ID, USER_ID)
                        .content(mapper.writeValueAsString(SecurityAnalysisParametersInfos.builder().build())))
                .andExpectAll(
                        status().isOk(),
                        content().contentType(MediaType.APPLICATION_JSON)).andReturn();
        String resultAsString = mvcResult.getResponse().getContentAsString();
        SecurityAnalysisResult securityAnalysisResult = mapper.readValue(resultAsString, SecurityAnalysisResult.class);

        assertThat(RESULT_NO_CONTINGENCY_VARIANT, new MatcherJson<>(mapper, securityAnalysisResult));
    }

    @Test
    void getZippedCsvResultsFromCustomData() throws Exception {
        final String expectedCsvFile = "/results/n-result-fr-custom.csv";
        final String lang = "fr";
        final List<String> header = getCsvHeaderFromResource(expectedCsvFile, lang);

        // Build binary/zipped data from custom DTOs rather than from AS results.
        PreContingencyLimitViolationResultDTO dto = PreContingencyLimitViolationResultDTO.builder()
                .subjectId("Ouvrage")
                .limitViolation(LimitViolationDTO.builder()
                    .locationId("BUS")
                    .limitName("lim_name")
                    .acceptableDuration(100)
                    .patlLoading(111.5)
                    .patlLimit(80.66)
                    .upcomingAcceptableDuration(Integer.MAX_VALUE)
                    .build())
                .build();
        PreContingencyLimitViolationResultDTO dto2 = PreContingencyLimitViolationResultDTO.builder()
                .subjectId("Ouvrage2")
                .limitViolation(LimitViolationDTO.builder()
                        .locationId("BUS2")
                        .limitName("lim_name2")
                        .acceptableDuration(100)
                        .patlLoading(111.5)
                        .patlLimit(80.66)
                        .upcomingAcceptableDuration(1000)
                        .build())
                .build();
        List<List<String>> csvRows = List.of(dto.toCsvRow(ENUM_TRANSLATIONS_FR, lang), dto2.toCsvRow(ENUM_TRANSLATIONS_FR, lang));
        byte[] resultAsByteArray = csvRowsToZippedCsv(header, lang, csvRows);
        // and compare with the expected file
        checkCsvResultFromBytes(expectedCsvFile, resultAsByteArray);
    }

    private List<String> getCsvHeaderFromResource(String resourcePath, String lang) {
        List<String> lines = readLinesFromFilePath(resourcePath, 1);
        String header = lines.isEmpty() ? "" : lines.getFirst();
        return Arrays.asList(header.strip().split("en".equalsIgnoreCase(lang) ? "," : ";"));
    }

    private void checkAllZippedCsvResults() throws Exception {
        SQLStatementCountValidator.reset();
        checkZippedCsvResult("n-result", "/results/n-result-en.csv", "en",
                AbstractLimitViolationEntity.Fields.subjectLimitViolation + SpecificationUtils.FIELD_SEPARATOR + SubjectLimitViolationEntity.Fields.subjectId, null);
        /*
         * SELECT
         * assert result exists
         * get all results
         */
        assertRequestsCount(2, 0, 0, 0);

        SQLStatementCountValidator.reset();
        checkZippedCsvResult("n-result", "/results/n-result-fr.csv", "fr",
                AbstractLimitViolationEntity.Fields.subjectLimitViolation + SpecificationUtils.FIELD_SEPARATOR + SubjectLimitViolationEntity.Fields.subjectId, null);

        SQLStatementCountValidator.reset();
        checkZippedCsvResult("nmk-contingencies-result", "/results/nmk-contingencies-result-en.csv", "en", ContingencyEntity.Fields.contingencyId, null);

        /*
         * SELECT
         * assert result exists
         * get all contingencies
         * join contingency_entity_contingency_elements
         * join contingency_limit_violation and subject_limit_violation
         */
        assertRequestsCount(5, 0, 0, 0);

        SQLStatementCountValidator.reset();
        checkZippedCsvResult("nmk-contingencies-result", "/results/nmk-contingencies-result-fr.csv", "fr", ContingencyEntity.Fields.contingencyId, null);
        assertRequestsCount(5, 0, 0, 0);

        SQLStatementCountValidator.reset();
        checkZippedCsvResult("nmk-constraints-result", "/results/nmk-constraints-result-en.csv", "en", SubjectLimitViolationEntity.Fields.subjectId, null);
        /*
         * SELECT
         * assert result exists
         * get all subject_limit_violations
         * join contingency_limit_violation
         * join contingency_entity_contingency_elements
         */
        assertRequestsCount(5, 0, 0, 0);

        SQLStatementCountValidator.reset();
        checkZippedCsvResult("nmk-constraints-result", "/results/nmk-constraints-result-fr.csv", "fr", SubjectLimitViolationEntity.Fields.subjectId, null);
        assertRequestsCount(5, 0, 0, 0);

        SQLStatementCountValidator.reset();
        checkZippedCsvResult("nmk-cut-off-power-result", "/results/nmk-cut-off-power-result-en.csv", "en", ContingencyEntity.Fields.contingencyId, null);

        assertRequestsCount(3, 0, 0, 0);

        SQLStatementCountValidator.reset();
        checkZippedCsvResult("nmk-cut-off-power-result", "/results/nmk-cut-off-power-result-fr.csv", "fr", ContingencyEntity.Fields.contingencyId, null);
        assertRequestsCount(3, 0, 0, 0);
    }

    private void checkFiltersOnZippedCsvResults() throws Exception {
        List<ResourceFilterDTO> filterN = List.of(new ResourceFilterDTO(ResourceFilterDTO.DataType.TEXT,
                ResourceFilterDTO.Type.EQUALS, new String[]{"CURRENT"}, AbstractLimitViolationEntity.Fields.limitType));
        List<ResourceFilterDTO> filterNmK = List.of(new ResourceFilterDTO(ResourceFilterDTO.DataType.TEXT, ResourceFilterDTO.Type.EQUALS,
                new String[]{"CURRENT"}, SubjectLimitViolationEntity.Fields.contingencyLimitViolations + SpecificationUtils.FIELD_SEPARATOR + AbstractLimitViolationEntity.Fields.limitType));
        List<ResourceFilterDTO> filterPowerCutOff = List.of(new ResourceFilterDTO(ResourceFilterDTO.DataType.NUMBER, ResourceFilterDTO.Type.NOT_EQUAL,
                "0", ContingencyEntity.Fields.connectivityResult + SpecificationUtils.FIELD_SEPARATOR + ConnectivityResultEmbeddable.Fields.disconnectedLoadActivePower));

        checkZippedCsvResult("n-result", "/results/n-result-with-filter-en.csv", "en",
                AbstractLimitViolationEntity.Fields.subjectLimitViolation + SpecificationUtils.FIELD_SEPARATOR + SubjectLimitViolationEntity.Fields.subjectId, filterN);
        checkZippedCsvResult("nmk-contingencies-result", "/results/nmk-contingencies-result-with-filter-en.csv", "en", ContingencyEntity.Fields.contingencyId, filterNmK);
        checkZippedCsvResult("nmk-constraints-result", "/results/nmk-constraints-result-with-filter-en.csv", "en", SubjectLimitViolationEntity.Fields.subjectId, filterNmK);

        checkZippedCsvResult("nmk-cut-off-power-result", "/results/nmk-cut-off-power-result-with-filter-en.csv", "en", ContingencyEntity.Fields.contingencyId, filterPowerCutOff);
    }

    private void checkCsvResultFromBytes(String expectedCsvResource, byte[] resultAsByteArray) throws Exception {
        // get zip file stream
        try (ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(resultAsByteArray));
            ByteArrayOutputStream contentOutputStream = new ByteArrayOutputStream();
            ByteArrayOutputStream expectedContentOutputStream = new ByteArrayOutputStream()) {
            // get first entry
            ZipEntry zipEntry = zin.getNextEntry();
            // check zip entry name
            assertEquals(CsvExportUtils.CSV_RESULT_FILE_NAME, zipEntry.getName());
            // get entry content as outputStream
            StreamUtils.copy(zin, contentOutputStream);

            // get expected content as outputStream
            InputStream csvStream = getClass().getResourceAsStream(expectedCsvResource);
            StreamUtils.copy(csvStream, expectedContentOutputStream);

            // For debug
            LOGGER.info("CSV result  :\n {}", contentOutputStream);
            LOGGER.info("CSV expected:\n {}", expectedContentOutputStream);

            // using bytearray comparison to check BOM presence in CSV files
            Assertions.assertThat(contentOutputStream.toByteArray()).isEqualTo(expectedContentOutputStream.toByteArray());
            zin.closeEntry();
        }
    }

    private void checkZippedCsvResult(String resultType, String expectedCsvResource, String lang, String sortField, List<ResourceFilterDTO> filter) throws Exception {
        CsvTranslationDTO csvTranslationDTO = CsvTranslationDTO.builder()
                .headers(getCsvHeaderFromResource(expectedCsvResource, lang))
                .enumValueTranslations("en".equalsIgnoreCase(lang) ? ENUM_TRANSLATIONS_EN : ENUM_TRANSLATIONS_FR)
                .language(lang)
                .build();

        String jsonFilter = new ObjectMapper().writeValueAsString(filter);
        String encodedFilter = URLEncoder.encode(jsonFilter, StandardCharsets.UTF_8);

        // get csv file as binary (zip)
        byte[] resultAsByteArray = mockMvc.perform(post("/" + VERSION + "/results/" + RESULT_UUID + "/" + resultType + "/csv")
                        .param("sort", sortField)
                        .param("filters", encodedFilter)
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(csvTranslationDTO)))
            .andExpectAll(
                status().isOk(),
                content().contentType(APPLICATION_OCTET_STREAM_VALUE)
            ).andReturn().getResponse().getContentAsByteArray();

        checkCsvResultFromBytes(expectedCsvResource, resultAsByteArray);
    }

    private void assertResultNotFound(UUID resultUuid) throws Exception {
        mockMvc.perform(get("/" + VERSION + "/results/" + resultUuid + "/n-result"))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/" + VERSION + "/results/" + resultUuid + "/nmk-contingencies-result/paged"))
            .andExpect(status().isNotFound());

        mockMvc.perform(get("/" + VERSION + "/results/" + resultUuid + "/nmk-constraints-result/paged"))
            .andExpect(status().isNotFound());

        mockMvc.perform(get("/" + VERSION + "/results/" + resultUuid + "/nmk-cut-off-power-result/paged"))
                .andExpect(status().isNotFound());
    }
}
