/**
 * Copyright (c) 2020, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */
package org.gridsuite.securityanalysis.server.service;

import com.powsybl.iidm.network.Network;
import lombok.Getter;
import lombok.Setter;
import org.gridsuite.computation.dto.ReportInfos;
import org.gridsuite.computation.dto.loadflow.PreparedLoadFlowParameters;
import org.gridsuite.computation.dto.securityanalysis.EnrichedSecurityAnalysisResultDTO;
import org.gridsuite.computation.securityanalysis.SecurityAnalysisPreprocessor;
import org.gridsuite.computation.service.AbstractComputationRunContext;
import org.gridsuite.securityanalysis.server.dto.ContingencyInfos;
import org.gridsuite.securityanalysis.server.dto.SecurityAnalysisParametersDTO;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * @author Geoffroy Jamgotchian <geoffroy.jamgotchian at rte-france.com>
 */
@Getter
public class SecurityAnalysisRunContext extends AbstractComputationRunContext<SecurityAnalysisParametersDTO> {
    @Setter
    private List<ContingencyInfos> contingencies;

    @Setter
    private Network inMemoryNetwork;

    @Setter
    private EnrichedSecurityAnalysisResultDTO enrichedResult;

    public SecurityAnalysisRunContext(UUID networkUuid, String variantId,
                                      String receiver, String provider, SecurityAnalysisParametersDTO parameters, PreparedLoadFlowParameters loadFlowParameters,
                                      ReportInfos reportContext, String userId) {
        this(
                networkUuid,
                variantId,
                receiver,
                provider,
                buildParameters(parameters, loadFlowParameters),
                new ReportInfos(reportContext.reportUuid(), reportContext.reporterId(), reportContext.computationType()),
                userId
        );
    }

    public SecurityAnalysisRunContext(UUID networkUuid, String variantId,
                                      String receiver, String provider, SecurityAnalysisParametersDTO parameters,
                                      ReportInfos reportContext, String userId) {
        super(networkUuid, variantId, receiver, reportContext, userId, provider, parameters);
    }

    private static SecurityAnalysisParametersDTO buildParameters(SecurityAnalysisParametersDTO parameters,
                                                                 PreparedLoadFlowParameters loadFlowParameters) {
        Objects.requireNonNull(loadFlowParameters);
        SecurityAnalysisPreprocessor.prepareParameters(parameters.securityAnalysisParameters(), loadFlowParameters.parameters());
        return parameters;
    }
}
