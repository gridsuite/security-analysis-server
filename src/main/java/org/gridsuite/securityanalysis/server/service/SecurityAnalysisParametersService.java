/**
 * Copyright (c) 2024, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */
package org.gridsuite.securityanalysis.server.service;

import com.powsybl.security.SecurityAnalysisParameters;
import lombok.NonNull;
import org.gridsuite.computation.dto.ReportInfos;
import org.gridsuite.computation.dto.loadflow.PreparedLoadFlowParameters;
import org.gridsuite.computation.dto.securityanalysis.LimitReductionsByVoltageLevel;
import org.gridsuite.computation.dto.securityanalysis.PreparedSecurityAnalysisParameters;
import org.gridsuite.computation.error.ComputationException;
import org.gridsuite.computation.securityanalysis.SecurityAnalysisPreprocessor;
import org.gridsuite.securityanalysis.server.dto.*;
import org.gridsuite.securityanalysis.server.dto.parameters.ContingencyListsInfos;
import org.gridsuite.securityanalysis.server.dto.parameters.SecurityAnalysisParametersValues;
import org.gridsuite.securityanalysis.server.entities.SecurityAnalysisParametersEntity;
import org.gridsuite.securityanalysis.server.repositories.SecurityAnalysisParametersRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import static org.gridsuite.computation.error.ComputationBusinessErrorCode.PARAMETERS_NOT_FOUND;

/**
 * @author Abdelsalem HEDHILI <abdelsalem.hedhili at rte-france.com>
 */
@Service
public class SecurityAnalysisParametersService {

    private final SecurityAnalysisParametersRepository securityAnalysisParametersRepository;

    private final LoadFlowService loadFlowService;

    private final String defaultProvider;

    private final LimitReductionService limitReductionService;

    private static final double DEFAULT_FLOW_PROPORTIONAL_THRESHOLD = 0.1; // meaning 10.0 %
    private static final double DEFAULT_LOW_VOLTAGE_PROPORTIONAL_THRESHOLD = 0.01; // meaning 1.0 %
    private static final double DEFAULT_HIGH_VOLTAGE_PROPORTIONAL_THRESHOLD = 0.01; // meaning 1.0 %
    private static final double DEFAULT_LOW_VOLTAGE_ABSOLUTE_THRESHOLD = 1.0; // 1.0 kV
    private static final double DEFAULT_HIGH_VOLTAGE_ABSOLUTE_THRESHOLD = 1.0; // 1.0 kV
    private static final List<ContingencyListsInfos> DEFAULT_CONTINGENCY_LISTS_INFOS = new ArrayList<>();

    public SecurityAnalysisParametersService(@NonNull SecurityAnalysisParametersRepository securityAnalysisParametersRepository, @NonNull LoadFlowService loadFlowService,
                                             @Value("${security-analysis.default-provider}") String defaultProvider, @NonNull LimitReductionService limitReductionService) {
        this.securityAnalysisParametersRepository = Objects.requireNonNull(securityAnalysisParametersRepository);
        this.loadFlowService = loadFlowService;
        this.defaultProvider = defaultProvider;
        this.limitReductionService = limitReductionService;
    }

    @Transactional(readOnly = true)
    public SecurityAnalysisRunContext createRunContext(UUID networkUuid, String variantId, RunContextParametersInfos runContextParametersInfos,
                                                       String receiver, ReportInfos reportInfos, String userId) {
        Optional<SecurityAnalysisParametersEntity> securityAnalysisParametersEntity = Optional.empty();
        if (runContextParametersInfos.getSecurityAnalysisParametersUuid() != null) {
            securityAnalysisParametersEntity = securityAnalysisParametersRepository.findById(runContextParametersInfos.getSecurityAnalysisParametersUuid());
        }

        String provider = securityAnalysisParametersEntity.map(SecurityAnalysisParametersEntity::getProvider).orElse(null);
        String providerToUse = provider != null ? provider : defaultProvider;
        PreparedLoadFlowParameters loadFlowParameters = null;
        if (runContextParametersInfos.getLoadFlowParametersUuid() != null) {
            loadFlowParameters = loadFlowService.getLoadFlowParameters(runContextParametersInfos.getLoadFlowParametersUuid(), providerToUse);
        }

        SecurityAnalysisParametersDTO parameters = toSecurityAnalysisParameters(securityAnalysisParametersEntity.orElse(null));
        return new SecurityAnalysisRunContext(
                networkUuid,
                variantId,
                receiver,
                providerToUse,
                parameters,
                loadFlowParameters,
                new ReportInfos(reportInfos.reportUuid(), reportInfos.reporterId(), reportInfos.computationType()),
                userId);
    }

    @Transactional(readOnly = true)
    public Optional<PreparedSecurityAnalysisParameters> getPreparedParameters(UUID securityAnalysisParametersUuid, UUID loadFlowParametersUuid) {
        Optional<SecurityAnalysisParametersEntity> entity = securityAnalysisParametersUuid == null
                ? Optional.empty()
                : securityAnalysisParametersRepository.findById(securityAnalysisParametersUuid);
        if (securityAnalysisParametersUuid != null && entity.isEmpty()) {
            return Optional.empty();
        }
        String provider = entity.map(SecurityAnalysisParametersEntity::getProvider).filter(Objects::nonNull).orElse(defaultProvider);
        PreparedLoadFlowParameters loadFlowParameters = loadFlowService.getLoadFlowParameters(loadFlowParametersUuid, provider);
        SecurityAnalysisParametersDTO values = toSecurityAnalysisParameters(entity.orElse(null));
        SecurityAnalysisPreprocessor.prepareParameters(values.securityAnalysisParameters(), loadFlowParameters.parameters());
        List<LimitReductionsByVoltageLevel> limitReductions = limitReductionService.createLimitReductions(values.limitReductions());
        return Optional.of(new PreparedSecurityAnalysisParameters(provider, values.securityAnalysisParameters(),
                values.contingencyListUuids(), limitReductions));
    }

    public SecurityAnalysisParametersDTO toSecurityAnalysisParameters(SecurityAnalysisParametersEntity entity) {
        SecurityAnalysisParameters securityAnalysisParameters = SecurityAnalysisParameters.load();
        List<List<Double>> limitReductions = new ArrayList<>();
        List<UUID> activatedContingencyListUuids = new ArrayList<>();
        if (entity == null) {
            // the default values are overloaded
            securityAnalysisParameters.setIncreasedViolationsParameters(getIncreasedViolationsParameters(DEFAULT_FLOW_PROPORTIONAL_THRESHOLD, DEFAULT_LOW_VOLTAGE_PROPORTIONAL_THRESHOLD,
                    DEFAULT_LOW_VOLTAGE_ABSOLUTE_THRESHOLD, DEFAULT_HIGH_VOLTAGE_PROPORTIONAL_THRESHOLD, DEFAULT_HIGH_VOLTAGE_ABSOLUTE_THRESHOLD));
        } else {
            securityAnalysisParameters.setIncreasedViolationsParameters(getIncreasedViolationsParameters(entity.getFlowProportionalThreshold(), entity.getLowVoltageProportionalThreshold(),
                    entity.getLowVoltageAbsoluteThreshold(), entity.getHighVoltageProportionalThreshold(), entity.getHighVoltageAbsoluteThreshold()));
            limitReductions = entity.toLimitReductionsValues();
            activatedContingencyListUuids = entity.getActivatedContingencyListUuids();
        }

        if (limitReductions.isEmpty()) {
            limitReductions = limitReductionService.getDefaultValues();
        }
        return SecurityAnalysisParametersDTO.builder()
                .securityAnalysisParameters(securityAnalysisParameters)
                .contingencyListUuids(activatedContingencyListUuids)
                .limitReductions(limitReductions)
                .build();
    }

    public SecurityAnalysisParametersValues toSecurityAnalysisParametersValues(SecurityAnalysisParametersEntity entity) {
        return SecurityAnalysisParametersValues.builder()
                .provider(entity.getProvider())
                .flowProportionalThreshold(entity.getFlowProportionalThreshold())
                .highVoltageAbsoluteThreshold(entity.getHighVoltageAbsoluteThreshold())
                .highVoltageProportionalThreshold(entity.getHighVoltageProportionalThreshold())
                .lowVoltageAbsoluteThreshold(entity.getLowVoltageAbsoluteThreshold())
                .lowVoltageProportionalThreshold(entity.getLowVoltageProportionalThreshold())
                .contingencyListsInfos(Optional.of(
                        entity.getContingencyLists().stream()
                            .map(c -> new ContingencyListsInfos(
                                    new ArrayList<>(c.getContingencyListIds()),
                                    c.getDescription(),
                                    c.isActivated()))
                            .toList())
                        .filter(list -> !list.isEmpty()) // if empty list return null
                        .orElse(null))
                .limitReductions(getLimitReductionsForProvider(entity).orElse(null))
                .build();
    }

    private Optional<List<LimitReductionsByVoltageLevel>> getLimitReductionsForProvider(SecurityAnalysisParametersEntity entity) {
        // Only for some providers
        if (!limitReductionService.getProviders().contains(entity.getProvider())) {
            return Optional.empty();
        }
        List<List<Double>> limitReductionsValues = entity.toLimitReductionsValues();
        return Optional.of(limitReductionsValues.isEmpty() ? limitReductionService.createDefaultLimitReductions() : limitReductionService.createLimitReductions(limitReductionsValues));
    }

    public static SecurityAnalysisParameters.IncreasedViolationsParameters getIncreasedViolationsParameters(double flowProportionalThreshold, double lowVoltageProportionalThreshold, double
            lowVoltageAbsoluteThreshold, double highVoltageProportionalThreshold, double highVoltageAbsoluteThreshold) {
        SecurityAnalysisParameters.IncreasedViolationsParameters increasedViolationsParameters = new SecurityAnalysisParameters.IncreasedViolationsParameters();
        increasedViolationsParameters.setFlowProportionalThreshold(flowProportionalThreshold);
        increasedViolationsParameters.setLowVoltageAbsoluteThreshold(lowVoltageAbsoluteThreshold);
        increasedViolationsParameters.setLowVoltageProportionalThreshold(lowVoltageProportionalThreshold);
        increasedViolationsParameters.setHighVoltageAbsoluteThreshold(highVoltageAbsoluteThreshold);
        increasedViolationsParameters.setHighVoltageProportionalThreshold(highVoltageProportionalThreshold);
        return increasedViolationsParameters;
    }

    public SecurityAnalysisParametersValues getDefaultSecurityAnalysisParametersValues() {
        return SecurityAnalysisParametersValues.builder()
                .provider(defaultProvider)
                .lowVoltageAbsoluteThreshold(DEFAULT_LOW_VOLTAGE_ABSOLUTE_THRESHOLD)
                .lowVoltageProportionalThreshold(DEFAULT_LOW_VOLTAGE_PROPORTIONAL_THRESHOLD)
                .highVoltageAbsoluteThreshold(DEFAULT_HIGH_VOLTAGE_ABSOLUTE_THRESHOLD)
                .highVoltageProportionalThreshold(DEFAULT_HIGH_VOLTAGE_PROPORTIONAL_THRESHOLD)
                .flowProportionalThreshold(DEFAULT_FLOW_PROPORTIONAL_THRESHOLD)
                .contingencyListsInfos(DEFAULT_CONTINGENCY_LISTS_INFOS)
                .limitReductions(limitReductionService.createDefaultLimitReductions())
                .build();
    }

    @Transactional(readOnly = true)
    public Optional<SecurityAnalysisParametersValues> getParameters(UUID parametersUuid) {
        return securityAnalysisParametersRepository.findById(parametersUuid)
                .map(this::toSecurityAnalysisParametersValues);
    }

    public UUID createParameters(SecurityAnalysisParametersValues securityAnalysisParametersValues) {
        return securityAnalysisParametersRepository.save(securityAnalysisParametersValues.toEntity()).getId();
    }

    public UUID createDefaultParameters() {
        return securityAnalysisParametersRepository.save(getDefaultSecurityAnalysisParametersValues().toEntity()).getId();
    }

    @Transactional
    public Optional<UUID> duplicateParameters(UUID sourceParametersUuid) {
        Optional<SecurityAnalysisParametersValues> securityAnalysisParametersValuesOptional = securityAnalysisParametersRepository.findById(sourceParametersUuid).map(
                this::toSecurityAnalysisParametersValues);
        return securityAnalysisParametersValuesOptional.map(parametersValues -> securityAnalysisParametersRepository.save(new SecurityAnalysisParametersEntity(parametersValues)).getId());
    }

    @Transactional
    public UUID updateParameters(UUID parametersUuid, SecurityAnalysisParametersValues parametersInfos) {
        SecurityAnalysisParametersEntity securityAnalysisParametersEntity = securityAnalysisParametersRepository.findById(parametersUuid).orElseThrow(() -> new ComputationException(
                PARAMETERS_NOT_FOUND, "Could not find provided parameters"));
        securityAnalysisParametersEntity.update(parametersInfos);
        return securityAnalysisParametersEntity.getId();
    }

    @Transactional
    public UUID resetParameters(UUID parametersUuid) {
        SecurityAnalysisParametersEntity securityAnalysisParametersEntity = securityAnalysisParametersRepository.findById(parametersUuid).orElseThrow(() -> new ComputationException(
                PARAMETERS_NOT_FOUND, "Could not find provided parameters"));
        securityAnalysisParametersEntity.update(getDefaultSecurityAnalysisParametersValues());
        return securityAnalysisParametersEntity.getId();
    }

    public void deleteParameters(UUID parametersUuid) {
        securityAnalysisParametersRepository.deleteById(parametersUuid);
    }

    public List<LimitReductionsByVoltageLevel> getDefaultLimitReductions() {
        return limitReductionService.createDefaultLimitReductions();
    }

    @Transactional(readOnly = true)
    public String getProvider(final UUID parametersUuid) {
        return securityAnalysisParametersRepository.findById(parametersUuid).map(SecurityAnalysisParametersEntity::getProvider)
            .orElseThrow(() -> new ComputationException(PARAMETERS_NOT_FOUND, "Parameters uuid not found: " + parametersUuid));
    }
}
