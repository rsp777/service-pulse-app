package com.pawar.todo.amt.controller;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import com.pawar.todo.amt.model.AlertConfiguration;
import com.pawar.todo.amt.respository.*;
import com.pawar.todo.amt.service.AlertConfigurationService;

class ServiceAlertTargetContractTest {
    final AlertConfigurationRepository rules = mock(AlertConfigurationRepository.class);
    final ServerRepository servers = mock(ServerRepository.class);
    final ServiceRepository services = mock(ServiceRepository.class);
    MockMvc mvc;

    @BeforeEach void setup() {
        when(rules.save(any())).thenAnswer(call -> call.getArgument(0));
        when(rules.findById(5)).thenReturn(Optional.of(new AlertConfiguration()));
        when(servers.existsById(1)).thenReturn(true);
        when(services.existsById(7)).thenReturn(true);
        when(services.existsByIdAndServersId(7, 1)).thenReturn(true);
        mvc = MockMvcBuilders.standaloneSetup(new AlertConfigurationController(new AlertConfigurationService(
                rules, mock(AlertEventRepository.class), servers, services, null))).build();
    }

    private String request(String host, int service) {
        return """
                {"name":"Billing down","targetType":"SERVICE","serverId":%s,"serviceId":%d,
                 "conditionType":"SERVICE_STATUS","operator":"EQUALS","conditionValue":"DOWN","enabled":true}
                """.formatted(host, service);
    }

    @Test void savesAServiceOnTheSelectedHost() throws Exception {
        mvc.perform(post("/api/alerts").contentType("application/json").content(request("1", 7)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true));
        verify(rules).save(argThat(rule -> rule.getServerId() == 1 && rule.getServiceId() == 7));
    }

    @Test void editingLegacyGlobalRulePreservesItsScope() throws Exception {
        mvc.perform(put("/api/alerts/5").contentType("application/json").content(request("null", 7)))
            .andExpect(status().isOk());
        verify(rules).save(argThat(rule -> rule.getServerId() == null && rule.getServiceId() == 7));
    }

    @Test void rejectsMissingAndNonexistentServiceTargets() throws Exception {
        for (int id : new int[]{0, -1, 999}) {
            mvc.perform(post("/api/alerts").contentType("application/json").content(request("1", id)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.success").value(false));
        }
        mvc.perform(post("/api/alerts").contentType("application/json").content(request("1", 7).replace("\"serviceId\":7", "\"serviceId\":null")))
            .andExpect(status().isBadRequest());
        verify(rules, never()).save(any());
    }

    @Test void rejectsDeletedHostOrServiceNotRegisteredOnHostOnCreateAndUpdate() throws Exception {
        when(servers.existsById(2)).thenReturn(true);
        for (String host : new String[]{"0", "99", "2"}) {
            mvc.perform(post("/api/alerts").contentType("application/json").content(request(host, 7)))
                .andExpect(status().isBadRequest());
            mvc.perform(put("/api/alerts/5").contentType("application/json").content(request(host, 7)))
                .andExpect(status().isBadRequest());
        }
        verify(rules, never()).save(any());
    }
}
