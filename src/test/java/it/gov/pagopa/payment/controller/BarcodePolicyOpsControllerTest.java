package it.gov.pagopa.payment.controller;

import it.gov.pagopa.payment.controller.payment.BarcodePolicyOpsControllerImpl;
import it.gov.pagopa.payment.service.barcodepolicy.BarcodePolicyBackfillService;
import it.gov.pagopa.payment.service.barcodepolicy.BarcodePolicyReconciliationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(value = BarcodePolicyOpsControllerImpl.class,
        excludeAutoConfiguration = {UserDetailsServiceAutoConfiguration.class, SecurityAutoConfiguration.class})
@AutoConfigureMockMvc(addFilters = false)
class BarcodePolicyOpsControllerTest {

    private static final String ENDPOINT = "/idpay/internal/payment/barcode-policies";

    @Autowired
    private MockMvc mockMvc;
    @MockitoBean
    private BarcodePolicyBackfillService backfillService;
    @MockitoBean
    private BarcodePolicyReconciliationService reconciliationService;

    @Test
    void backfillReturnsTheRunSummary() throws Exception {
        when(backfillService.backfill()).thenReturn(new BarcodePolicyBackfillService.Summary(
                3, 2, 0, 1, 0, List.of("projected a", "projected b", "skipped")));

        mockMvc.perform(post(ENDPOINT + "/backfill"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scanned").value(3))
                .andExpect(jsonPath("$.projected").value(2))
                .andExpect(jsonPath("$.skippedNotBarcode").value(1))
                .andExpect(jsonPath("$.rejected").value(0));

        verify(backfillService).backfill();
    }

    @Test
    void reconcileReturnsTheRunSummary() throws Exception {
        when(reconciliationService.reconcile()).thenReturn(new BarcodePolicyReconciliationService.Summary(
                2, 2, List.of()));

        mockMvc.perform(post(ENDPOINT + "/reconcile"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.policiesChecked").value(2))
                .andExpect(jsonPath("$.divergences").isEmpty());

        verify(reconciliationService).reconcile();
    }
}
