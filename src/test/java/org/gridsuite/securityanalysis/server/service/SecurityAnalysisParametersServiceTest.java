/**
 * Copyright (c) 2026, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */
package org.gridsuite.securityanalysis.server.service;

import com.powsybl.loadflow.LoadFlowParameters;
import org.gridsuite.computation.dto.ReportInfos;
import org.gridsuite.computation.dto.loadflow.PreparedLoadFlowParameters;
import org.gridsuite.computation.error.ComputationException;
import org.gridsuite.securityanalysis.server.dto.RunContextParametersInfos;
import org.gridsuite.securityanalysis.server.dto.SecurityAnalysisParametersDTO;
import org.gridsuite.securityanalysis.server.dto.parameters.SecurityAnalysisParametersValues;
import org.gridsuite.securityanalysis.server.entities.ParametersContingencyListEntity;
import org.gridsuite.securityanalysis.server.entities.SecurityAnalysisParametersEntity;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;
import java.util.UUID;

import static org.gridsuite.computation.error.ComputationBusinessErrorCode.PARAMETERS_NOT_FOUND;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author Caroline Jeandat {@literal <caroline.jeandat at rte-france.com>}
 */
@SpringBootTest
class SecurityAnalysisParametersServiceTest {

    @Autowired
    SecurityAnalysisParametersService securityAnalysisParametersService;

    @MockitoBean
    LoadFlowService loadFlowService;

    private static final UUID CONTINGENCY_LIST_ID = UUID.fromString("3f7c9e2a-8b41-4d6a-a1f3-9c5b72e8d4af");
    private static final UUID DEACTIVATED_CONTINGENCY_LIST_ID = UUID.fromString("b8a4f2c1-6d3e-4a9b-92f7-1e5c8d7a3b60");

    @Test
    void getProviderTest() {
        String provider = "provider";
        UUID parametersUuid = securityAnalysisParametersService.createParameters(SecurityAnalysisParametersValues.builder()
                .provider(provider)
                .build());

        assertEquals(provider, securityAnalysisParametersService.getProvider(parametersUuid));
    }

    @Test
    void getProviderNotFoundTest() {
        UUID parametersUuid = UUID.randomUUID();

        ComputationException exception = assertThrows(ComputationException.class, () -> securityAnalysisParametersService.getProvider(parametersUuid));
        assertEquals(PARAMETERS_NOT_FOUND, exception.getBusinessErrorCode());
    }

    @Test
    void toSecurityAnalysisParametersWithContingencyListsTest() {
        // result securityAnalysisParameters should only contain the "activated" contingencyLists
        SecurityAnalysisParametersEntity entity = SecurityAnalysisParametersEntity.builder()
                .contingencyLists(List.of(
                        new ParametersContingencyListEntity(List.of(CONTINGENCY_LIST_ID), "", true),
                        new ParametersContingencyListEntity(List.of(DEACTIVATED_CONTINGENCY_LIST_ID), "", false)
                ))
                .limitReductions(List.of())
                .build();
        SecurityAnalysisParametersDTO parameters = securityAnalysisParametersService.toSecurityAnalysisParameters(entity);
        assertEquals(List.of(CONTINGENCY_LIST_ID), parameters.contingencyListUuids());

        SecurityAnalysisParametersEntity entityWithoutContingencyLists = SecurityAnalysisParametersEntity.builder()
                .contingencyLists(null)
                .limitReductions(List.of())
                .build();
        SecurityAnalysisParametersDTO parametersWithoutContingencyLists = securityAnalysisParametersService.toSecurityAnalysisParameters(entityWithoutContingencyLists);
        assertEquals(List.of(), parametersWithoutContingencyLists.contingencyListUuids());
    }

    @Test
    void nativeRunRequestsProviderDefaults() {
        UUID loadFlowParametersUuid = UUID.randomUUID();
        UUID securityAnalysisParametersUuid = securityAnalysisParametersService.createParameters(SecurityAnalysisParametersValues.builder()
                .provider("OpenLoadFlow")
                .build());
        LoadFlowParameters loadFlowParameters = new LoadFlowParameters().setTransformerVoltageControlOn(true);
        when(loadFlowService.getLoadFlowParameters(loadFlowParametersUuid, "OpenLoadFlow", false))
                .thenReturn(new PreparedLoadFlowParameters("OpenLoadFlow", loadFlowParameters));

        SecurityAnalysisRunContext context = securityAnalysisParametersService.createRunContext(
                UUID.randomUUID(), null, new RunContextParametersInfos(securityAnalysisParametersUuid, loadFlowParametersUuid),
                "receiver", new ReportInfos(null, null, "securityAnalysis"), "user");

        assertSame(loadFlowParameters, context.getParameters().securityAnalysisParameters().getLoadFlowParameters());
    }

    @Test
    void returnsPreparedParametersAndOnlyActivatedContingencies() {
        UUID loadFlowParametersUuid = UUID.randomUUID();
        UUID securityAnalysisParametersUuid = securityAnalysisParametersService.createParameters(SecurityAnalysisParametersValues.builder()
                .provider("OpenLoadFlow")
                .contingencyListsInfos(List.of(
                        new org.gridsuite.securityanalysis.server.dto.parameters.ContingencyListsInfos(List.of(CONTINGENCY_LIST_ID), "active", true),
                        new org.gridsuite.securityanalysis.server.dto.parameters.ContingencyListsInfos(List.of(DEACTIVATED_CONTINGENCY_LIST_ID), "inactive", false)))
                .build());
        LoadFlowParameters loadFlowParameters = LoadFlowParameters.load().setTransformerVoltageControlOn(true);
        when(loadFlowService.getLoadFlowParameters(loadFlowParametersUuid, "OpenLoadFlow", false))
                .thenReturn(new PreparedLoadFlowParameters("OpenLoadFlow", loadFlowParameters));

        var prepared = securityAnalysisParametersService.getPreparedParameters(securityAnalysisParametersUuid, loadFlowParametersUuid).orElseThrow();

        assertEquals("OpenLoadFlow", prepared.provider());
        assertSame(loadFlowParameters, prepared.parameters().getLoadFlowParameters());
        assertTrue(prepared.parameters().getLoadFlowParameters().isTransformerVoltageControlOn());
        assertEquals(List.of(CONTINGENCY_LIST_ID), prepared.contingencyListUuids());
        assertFalse(prepared.limitReductions().isEmpty());
        verify(loadFlowService).getLoadFlowParameters(loadFlowParametersUuid, "OpenLoadFlow", false);
    }
}
