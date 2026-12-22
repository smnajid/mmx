package com.mmx.order.config;

import com.mmx.order.adapter.out.persistence.JpaGlobalAccountDirectory;
import com.mmx.order.adapter.out.persistence.JpaGlobalAccountRepository;
import com.mmx.order.adapter.out.persistence.repository.SpringDataGlobalAccountRepository;
import com.mmx.order.application.port.in.HubResponsePolicyQuery;
import com.mmx.order.application.port.out.GlobalAccountDirectory;
import com.mmx.order.application.service.HubResponsePolicyService;
import com.mmx.order.application.service.HubResponseThresholds;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

@Configuration
@EnableConfigurationProperties(AwaitingHubProperties.class)
public class OrderRoutingModuleConfiguration {

    @Bean
    public GlobalAccountDirectory globalAccountDirectory(
            SpringDataGlobalAccountRepository springDataGlobalAccountRepository) {
        return new JpaGlobalAccountDirectory(springDataGlobalAccountRepository);
    }

    @Bean
    public com.mmx.order.application.port.out.GlobalAccountRepository globalAccountRepository(
            SpringDataGlobalAccountRepository springDataGlobalAccountRepository) {
        return new JpaGlobalAccountRepository(springDataGlobalAccountRepository);
    }

    @Bean
    public com.mmx.order.application.port.in.ManageGlobalAccountsUseCase manageGlobalAccountsUseCase(
            com.mmx.order.application.port.out.GlobalAccountRepository globalAccountRepository,
            com.mmx.order.application.port.out.LegalEntityRepository legalEntityRepository,
            com.mmx.order.application.port.out.HubScopeResolver hubScopeResolver,
            com.mmx.order.application.port.out.ReferenceDataMutationGuard mutationGuard) {
        return new com.mmx.order.application.service.ManageGlobalAccountsService(
                globalAccountRepository, legalEntityRepository, hubScopeResolver, mutationGuard);
    }

    @Bean
    public HubResponsePolicyQuery hubResponsePolicyQuery(AwaitingHubProperties properties) {
        return new HubResponsePolicyService(new HubResponseThresholds(
                requirePositive(properties.receivedOverdueAfter(), "received-overdue-after"),
                requirePositive(properties.routedOverdueAfter(), "routed-overdue-after")));
    }

    private static Duration requirePositive(Duration threshold, String property) {
        if (threshold == null || !threshold.isPositive()) {
            throw new IllegalStateException(
                    "mmx.routing.awaiting-hub." + property + " must be set to a positive duration");
        }
        return threshold;
    }
}
