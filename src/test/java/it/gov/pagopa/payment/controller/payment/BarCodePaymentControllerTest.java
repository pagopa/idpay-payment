package it.gov.pagopa.payment.controller.payment;

import it.gov.pagopa.common.config.JsonConfig;
import it.gov.pagopa.common.web.dto.ErrorDTO;
import it.gov.pagopa.common.web.exception.ValidationExceptionHandler;
import it.gov.pagopa.payment.configuration.PaymentErrorManagerConfig;
import it.gov.pagopa.payment.configuration.ServiceExceptionConfig;
import it.gov.pagopa.payment.constants.PaymentConstants.ExceptionCode;
import it.gov.pagopa.payment.dto.*;
import it.gov.pagopa.payment.dto.barcode.AuthBarCodePaymentDTO;
import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeCreationRequest;
import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeResponse;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.enums.SyncTrxStatus;
import it.gov.pagopa.payment.exception.custom.BudgetExhaustedException;
import it.gov.pagopa.payment.exception.custom.TransactionInvalidException;
import it.gov.pagopa.payment.exception.custom.VoucherAmountExceedsBalanceException;
import it.gov.pagopa.payment.service.payment.BarCodePaymentService;
import it.gov.pagopa.payment.service.pdf.PdfService;
import it.gov.pagopa.payment.test.fakers.*;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(value = {BarCodePaymentControllerImpl.class}, excludeAutoConfiguration = {UserDetailsServiceAutoConfiguration.class, SecurityAutoConfiguration.class})
@AutoConfigureMockMvc(addFilters = false)
@Import({JsonConfig.class, PaymentErrorManagerConfig.class, ServiceExceptionConfig.class, ValidationExceptionHandler.class})
class BarCodePaymentControllerTest {

    @MockitoBean
    private BarCodePaymentService barCodePaymentService;

    @MockitoBean
    private PdfService pdfService;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void captureCommonTransactionByTrxCode() throws Exception {
        String initiativeId = "INITIATIVE_ID";
        String trxCode = "trxCode";
        String merchantId = "MERCHANT_ID";
        String pointOfSaleId = "POINT_OF_SALE_ID";
        String acquirerId = "ACQUIRER_ID";
        TransactionBarCodeResponse txrResponse = TransactionBarCodeResponseFaker.mockInstance(1);

        when(barCodePaymentService.capturePayment(initiativeId, trxCode, merchantId, pointOfSaleId, acquirerId)).thenReturn(txrResponse);

        MvcResult result = mockMvc.perform(MockMvcRequestBuilders
                .put("/idpay/payment/initiatives/{initiativeId}/bar-code/{trxCode}/capture", initiativeId, trxCode)
                .header("x-merchant-id", merchantId)
                .header("x-point-of-sale-id", pointOfSaleId)
                .header("x-acquirer-id", acquirerId)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
        ).andExpect(status().is2xxSuccessful()).andReturn();

        TransactionBarCodeResponse resultResponse = objectMapper.readValue(
                result.getResponse().getContentAsString(),
                TransactionBarCodeResponse.class);

        Assertions.assertNotNull(resultResponse);
        Assertions.assertEquals(txrResponse.getId(), resultResponse.getId());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"null", "1000", "9223372036854775807"})
    void createTransactionV2(String jsonAmount) throws Exception {
        Long amount = jsonAmount == null || "null".equals(jsonAmount) ? null : Long.valueOf(jsonAmount);
        TransactionBarCodeCreationRequest trxCreationReq = new TransactionBarCodeCreationRequest("INITIATIVE_ID", amount);
        String amountProperty = jsonAmount == null ? "" : ",\"voucherAmountCents\":" + jsonAmount;

        TransactionBarCodeResponse txrResponse = TransactionBarCodeResponseFaker.mockInstance(1);
        when(barCodePaymentService.createTransaction(trxCreationReq, "USER_ID")).thenReturn(txrResponse);

        MvcResult result = mockMvc.perform(
                        post("/idpay/payment/bar-code")
                                .header("X-API-Version", "v2")
                                .header("x-user-id", "USER_ID")
                                .contentType(MediaType.APPLICATION_JSON)
                                .accept(MediaType.APPLICATION_JSON)
                                .content("{\"initiativeId\":\"INITIATIVE_ID\"" + amountProperty + "}")
                ).andExpect(status().isCreated()).andReturn();

        TransactionBarCodeResponse resultResponse = objectMapper.readValue(
                result.getResponse().getContentAsString(),
                TransactionBarCodeResponse.class);

        Assertions.assertNotNull(resultResponse);
        Assertions.assertEquals(txrResponse.getId(), resultResponse.getId());
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.5", "1000.0", "1e3", "\"1000\"", "true", "9223372036854775808", "-9223372036854775809"})
    void createTransaction_rejectsInvalidAmountRepresentation(String jsonAmount) throws Exception {
        mockMvc.perform(post("/idpay/payment/bar-code")
                        .header("X-API-Version", "v2")
                        .header("x-user-id", "USER_ID")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"initiativeId\":\"INITIATIVE_ID\",\"voucherAmountCents\":" + jsonAmount + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ExceptionCode.PAYMENT_INVALID_REQUEST));

        verifyNoInteractions(barCodePaymentService);
    }

    @Test
    void createTransaction_returnsDedicatedErrorAboveBalance() throws Exception {
        when(barCodePaymentService.createTransaction(new TransactionBarCodeCreationRequest("INITIATIVE_ID", 600L), "USER_ID"))
                .thenThrow(new VoucherAmountExceedsBalanceException("INITIATIVE_ID"));

        mockMvc.perform(post("/idpay/payment/bar-code")
                        .header("X-API-Version", "v2")
                        .header("x-user-id", "USER_ID")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"initiativeId\":\"INITIATIVE_ID\",\"voucherAmountCents\":600}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ExceptionCode.VOUCHER_AMOUNT_EXCEEDS_BALANCE));
    }

    @Test
    void createTransaction_returnsBudgetExhaustedError() throws Exception {
        when(barCodePaymentService.createTransaction(new TransactionBarCodeCreationRequest("INITIATIVE_ID", 600L), "USER_ID"))
                .thenThrow(new BudgetExhaustedException("INITIATIVE_ID"));

        mockMvc.perform(post("/idpay/payment/bar-code")
                        .header("X-API-Version", "v2")
                        .header("x-user-id", "USER_ID")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"initiativeId\":\"INITIATIVE_ID\",\"voucherAmountCents\":600}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ExceptionCode.BUDGET_EXHAUSTED));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void createTransaction_returnsAmountNotValidError(long amount) throws Exception {
        when(barCodePaymentService.createTransaction(new TransactionBarCodeCreationRequest("INITIATIVE_ID", amount), "USER_ID"))
                .thenThrow(new TransactionInvalidException(ExceptionCode.AMOUNT_NOT_VALID, "The voucher amount must be positive"));

        mockMvc.perform(post("/idpay/payment/bar-code")
                        .header("X-API-Version", "v2")
                        .header("x-user-id", "USER_ID")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"initiativeId\":\"INITIATIVE_ID\",\"voucherAmountCents\":" + amount + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ExceptionCode.AMOUNT_NOT_VALID));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "v1")
    void createTransaction_usesLegacyContractWithoutV2(String apiVersion) throws Exception {
        TransactionBarCodeCreationRequest request = new TransactionBarCodeCreationRequest("INITIATIVE_ID", null);
        TransactionBarCodeResponse response = TransactionBarCodeResponseFaker.mockInstance(1);
        when(barCodePaymentService.createLegacyTransaction(request, "USER_ID")).thenReturn(response);

        var httpRequest = post("/idpay/payment/bar-code")
                .header("x-user-id", "USER_ID")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"initiativeId\":\"INITIATIVE_ID\"}");
        if (apiVersion != null) {
            httpRequest.header("X-API-Version", apiVersion);
        }

        mockMvc.perform(httpRequest).andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(response.getId()));
        verify(barCodePaymentService).createLegacyTransaction(request, "USER_ID");
        verifyNoMoreInteractions(barCodePaymentService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"v3", "", "v1,v2"})
    void createTransaction_rejectsUnsupportedVersion(String apiVersion) throws Exception {
        mockMvc.perform(post("/idpay/payment/bar-code")
                        .header("X-API-Version", apiVersion)
                        .header("x-user-id", "USER_ID")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"initiativeId\":\"INITIATIVE_ID\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ExceptionCode.PAYMENT_INVALID_REQUEST));

        verifyNoInteractions(barCodePaymentService);
    }

    @Test
    void createTransaction_rejectsRepeatedVersionHeader() throws Exception {
        mockMvc.perform(post("/idpay/payment/bar-code")
                        .header("X-API-Version", "v2", "v1")
                        .header("x-user-id", "USER_ID")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"initiativeId\":\"INITIATIVE_ID\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ExceptionCode.PAYMENT_INVALID_REQUEST));

        verifyNoInteractions(barCodePaymentService);
    }

    @Test
    void createTransaction_testMandatoryFields() throws Exception {
        List<String> expectedInvalidFields = List.of("initiativeId");

        MvcResult result = mockMvc.perform(
                        post("/idpay/payment/bar-code")
                                .header("x-user-id", "USER_ID")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{}"))
                .andExpect(status().isBadRequest())
                .andReturn();

        ErrorDTO actual = objectMapper.readValue(result.getResponse().getContentAsString(), ErrorDTO.class);
        assertEquals(ExceptionCode.PAYMENT_INVALID_REQUEST, actual.getCode());
        expectedInvalidFields.forEach(field -> assertTrue(actual.getMessage().contains(field)));
    }

    @Test
    void createTransaction_testMandatoryHeaders() throws Exception {
        TransactionBarCodeResponse body = TransactionBarCodeResponse.builder().initiativeId("INITIATIVE_ID").build();

        MvcResult result = mockMvc.perform(
                        post("/idpay/payment/bar-code")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andReturn();

        assertNotNull(result.getResponse().getContentAsString());

        String actual = "{\"code\":\"PAYMENT_INVALID_REQUEST\",\"message\":\"Required request header "
                + "'x-user-id' for method parameter type String is not present\"}";
        assertEquals(actual, result.getResponse().getContentAsString());
    }

    @Test
    void authorizeTransaction() throws Exception {
        String initiativeId = "INITIATIVEID1";
        AuthBarCodePaymentDTO authBarCodePaymentDTO = AuthBarCodePaymentDTO.builder()
                .amountCents(1000L)
                .idTrxAcquirer("ACQUIRERID1")
                .build();

        Transaction trx = TransactionFaker.mockInstance(1, SyncTrxStatus.CREATED);
        AuthPaymentDTO authPaymentDTO = AuthPaymentDTOFaker.mockInstance(1, trx);
        authPaymentDTO.setStatus(SyncTrxStatus.AUTHORIZED);
        authPaymentDTO.setRewards(null);

        when(barCodePaymentService.authPayment(initiativeId, trx.getTrxCode(), authBarCodePaymentDTO, "MERCHANTID1", "POINTOFSALEID1", "ACQUIRERID1")).thenReturn(authPaymentDTO);

        MvcResult result = mockMvc.perform(
                        put("/idpay/payment/initiatives/{initiativeId}/bar-code/{trxCode}/authorize", initiativeId, trx.getTrxCode())
                                .header("x-merchant-id", "MERCHANTID1")
                                .header("x-point-of-sale-id", "POINTOFSALEID1")
                                .header("x-acquirer-id", "ACQUIRERID1")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(authBarCodePaymentDTO)))
                .andExpect(status().isOk())
                .andReturn();

        AuthPaymentDTO resultResponse = objectMapper.readValue(result.getResponse().getContentAsString(), AuthPaymentDTO.class);

        Assertions.assertNotNull(resultResponse);
        Assertions.assertEquals(authPaymentDTO.getId(), resultResponse.getId());
    }

    @Test
    void authorizeTransaction_testMandatoryFields() throws Exception {
        List<String> expectedInvalidFields = List.of("amountCents");

        MvcResult result = mockMvc.perform(
                        put("/idpay/payment/initiatives/INITIATIVE_ID/bar-code/trxCode/authorize")
                                .header("x-merchant-id", "MERCHANT_ID")
                                .header("x-acquirer-id", "ACQUIRER_ID")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{}"))
                .andExpect(status().isBadRequest())
                .andReturn();

        ErrorDTO actual = objectMapper.readValue(result.getResponse().getContentAsString(), ErrorDTO.class);
        assertEquals(ExceptionCode.PAYMENT_INVALID_REQUEST, actual.getCode());
        expectedInvalidFields.forEach(field -> assertTrue(actual.getMessage().contains(field)));
    }

    @Test
    void authorizeTransaction_testMandatoryHeaders() throws Exception {
        AuthBarCodePaymentDTO authBarCodePaymentDTO = AuthBarCodePaymentDTO.builder()
                .amountCents(1000L)
                .idTrxAcquirer("ID_TRX_ACQUIRER")
                .build();

        MvcResult result = mockMvc.perform(
                        put("/idpay/payment/initiatives/INITIATIVE_ID/bar-code/trxCode/authorize")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(authBarCodePaymentDTO)))
                .andExpect(status().isBadRequest())
                .andReturn();

        assertNotNull(result.getResponse().getContentAsString());

        String actual = "{\"code\":\"PAYMENT_INVALID_REQUEST\",\"message\":\"Required request header "
                + "'x-merchant-id' for method parameter type String is not present\"}";
        assertEquals(actual, result.getResponse().getContentAsString());
    }

    @Test
    void previewPayment_ok() throws Exception {
        PreviewPaymentRequestDTO previewPaymentRequestDTO = PreviewPaymentRequestDTO.builder()
                .amountCents(BigDecimal.valueOf(100))
                .additionalProperties(Map.of("customField", "customValue"))
                .build();
        PreviewPaymentResultDTO previewPaymentResultDTO = buildPreviewPaymentResult(Map.of("customField", "validatedCustomValue"));

        when(barCodePaymentService.previewPayment(any(), any(), any(), any())).thenReturn(previewPaymentResultDTO);
        MvcResult result = mockMvc.perform(
                        put("/idpay/payment/initiatives/{initiativeId}/bar-code/{trxCode}/preview", "initiativeId", "trxCode")
                                .header("X-API-Version", "2")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(previewPaymentRequestDTO)))
                .andExpect(status().is2xxSuccessful())
                .andReturn();

        PreviewPaymentResponseDTO response = objectMapper.readValue(result.getResponse().getContentAsString(), PreviewPaymentResponseDTO.class);
        assertEquals(Map.of("customField", "validatedCustomValue"), response.getAdditionalProperties());
        assertNull(response.getTrxEndDate());
        verify(barCodePaymentService).previewPayment("initiativeId", "trxCode", Map.of("customField", "customValue"), 100L);
    }

    @Test
    void previewPayment_withoutApiVersion_omitsTrxEndDate() throws Exception {
        PreviewPaymentRequestDTO request = PreviewPaymentRequestDTO.builder()
                .amountCents(BigDecimal.valueOf(100))
                .build();
        when(barCodePaymentService.previewPayment(any(), any(), any(), any()))
                .thenReturn(buildPreviewPaymentResult(Map.of()));

        MvcResult result = mockMvc.perform(
                        put("/idpay/payment/initiatives/{initiativeId}/bar-code/{trxCode}/preview", "initiativeId", "trxCode")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode response = objectMapper.readTree(result.getResponse().getContentAsString());
        assertFalse(response.has("trxEndDate"));
    }

    @Test
    void previewPayment_withoutAdditionalProperties() throws Exception {
        PreviewPaymentRequestDTO previewPaymentRequestDTO = PreviewPaymentRequestDTO.builder()
                .amountCents(BigDecimal.valueOf(100))
                .build();
        PreviewPaymentResultDTO previewPaymentResultDTO = buildPreviewPaymentResult(Map.of());

        when(barCodePaymentService.previewPayment(any(), any(), any(), any())).thenReturn(previewPaymentResultDTO);
        MvcResult result = mockMvc.perform(
                        put("/idpay/payment/initiatives/{initiativeId}/bar-code/{trxCode}/preview", "initiativeId", "trxCode")
                                .header("X-API-Version", "2")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(previewPaymentRequestDTO)))
                .andExpect(status().is2xxSuccessful())
                .andReturn();

        PreviewPaymentResponseDTO response = objectMapper.readValue(result.getResponse().getContentAsString(), PreviewPaymentResponseDTO.class);
        assertEquals(Map.of(), response.getAdditionalProperties());
        verify(barCodePaymentService).previewPayment("initiativeId", "trxCode", null, 100L);
    }

    @Test
    void previewPaymentV2_ok() throws Exception {
        PreviewPaymentRequestDTO previewPaymentRequestDTO = PreviewPaymentRequestDTO.builder()
                .amountCents(BigDecimal.valueOf(100))
                .additionalProperties(Map.of("customField", "customValue"))
                .build();
        PreviewPaymentResultDTO previewPaymentResultDTO = buildPreviewPaymentResult(Map.of("customField", "validatedCustomValue"));

        when(barCodePaymentService.previewPayment(any(), any(), any(), any())).thenReturn(previewPaymentResultDTO);
        MvcResult result = mockMvc.perform(
                        put("/idpay/payment/initiatives/{initiativeId}/bar-code/{trxCode}/preview", "initiativeId", "trxCode")
                                .header("X-API-Version", "2")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(previewPaymentRequestDTO)))
                .andExpect(status().is2xxSuccessful())
                .andReturn();

        PreviewPaymentResponseDTO response = objectMapper.readValue(result.getResponse().getContentAsString(), PreviewPaymentResponseDTO.class);
        assertEquals(Map.of("customField", "validatedCustomValue"), response.getAdditionalProperties());
        JsonNode jsonNode = objectMapper.readTree(result.getResponse().getContentAsString());
        assertFalse(jsonNode.has("trxEndDate"));
        assertFalse(jsonNode.has("productName"));
        assertFalse(jsonNode.has("productGtin"));
        verify(barCodePaymentService).previewPayment("initiativeId", "trxCode", Map.of("customField", "customValue"), 100L);
    }

    @Test
    void previewPaymentV3_includesTrxEndDate() throws Exception {
        PreviewPaymentRequestDTO request = PreviewPaymentRequestDTO.builder()
                .amountCents(BigDecimal.valueOf(100))
                .build();
        OffsetDateTime trxEndDate = OffsetDateTime.parse("2026-12-10T16:00:00+01:00");
        PreviewPaymentResultDTO previewPaymentResultDTO = buildPreviewPaymentResult(Map.of());
        previewPaymentResultDTO.setTrxEndDate(trxEndDate);
        when(barCodePaymentService.previewPayment(any(), any(), any(), any()))
                .thenReturn(previewPaymentResultDTO);

        MvcResult result = mockMvc.perform(
                        put("/idpay/payment/initiatives/{initiativeId}/bar-code/{trxCode}/preview", "initiativeId", "trxCode")
                                .header("X-API-Version", "3")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andReturn();

        PreviewPaymentResponseDTO resultPreview = objectMapper.readValue(
                result.getResponse().getContentAsString(),
                PreviewPaymentResponseDTO.class);
        assertNotNull(resultPreview.getTrxEndDate());
        assertEquals(trxEndDate.toInstant(), resultPreview.getTrxEndDate().toInstant());
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "4", "3,2"})
    void previewPayment_rejectsUnsupportedApiVersion(String apiVersion) throws Exception {
        PreviewPaymentRequestDTO request = PreviewPaymentRequestDTO.builder()
                .amountCents(BigDecimal.valueOf(100))
                .build();

        mockMvc.perform(
                        put("/idpay/payment/initiatives/{initiativeId}/bar-code/{trxCode}/preview", "initiativeId", "trxCode")
                                .header("X-API-Version", apiVersion)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ExceptionCode.PAYMENT_INVALID_REQUEST));

        verifyNoInteractions(barCodePaymentService);
    }

    @Test
    void previewPaymentV2_missingAmount() throws Exception {
        PreviewPaymentRequestDTO previewPaymentRequestDTO = PreviewPaymentRequestDTO.builder()
                .additionalProperties(Map.of("customField", "customValue"))
                .build();

        MvcResult result = mockMvc.perform(
                        put("/idpay/payment/initiatives/{initiativeId}/bar-code/{trxCode}/preview", "initiativeId", "trxCode")
                                .header("X-API-Version", "2")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(previewPaymentRequestDTO)))
                .andExpect(status().isBadRequest())
                .andReturn();

        ErrorDTO actual = objectMapper.readValue(result.getResponse().getContentAsString(), ErrorDTO.class);
        assertEquals(ExceptionCode.PAYMENT_INVALID_REQUEST, actual.getCode());
        assertTrue(actual.getMessage().contains("amountCents"));
    }

    @Test
    void previewPaymentV2_negativeAmount() throws Exception {
        PreviewPaymentRequestDTO previewPaymentRequestDTO = PreviewPaymentRequestDTO.builder()
                .amountCents(BigDecimal.valueOf(-100L))
                .additionalProperties(Map.of("customField", "customValue"))
                .build();

        mockMvc.perform(
                        put("/idpay/payment/initiatives/{initiativeId}/bar-code/{trxCode}/preview", "initiativeId", "trxCode")
                                .header("X-API-Version", "2")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(previewPaymentRequestDTO)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ExceptionCode.REWARD_NOT_VALID));
        verifyNoInteractions(barCodePaymentService);
    }


    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "v1")
    void retrievePayment_usesLegacyContractWithoutV2(String apiVersion) throws Exception {
        String userId = "USER_ID";
        String initiativeId = "INITIATIVE_ID";
        TransactionBarCodeResponse txrResponse = TransactionBarCodeResponseFaker.mockInstance(1);
        when(barCodePaymentService.findOldestNotAuthorized(userId, initiativeId)).thenReturn(txrResponse);

        var httpRequest = get("/idpay/payment/initiatives/{initiativeId}/bar-code", initiativeId)
                .param("mode", "LATEST")
                .header("x-user-id", userId)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON);
        if (apiVersion != null) {
            httpRequest.header("X-API-Version", apiVersion);
        }

        MvcResult result = mockMvc.perform(httpRequest)
                .andExpect(status().isOk())
                .andReturn();

        TransactionBarCodeResponse resultResponse = objectMapper.readValue(
                result.getResponse().getContentAsString(),
                TransactionBarCodeResponse.class);

        Assertions.assertNotNull(resultResponse);
        Assertions.assertEquals(txrResponse.getId(), resultResponse.getId());
        verify(barCodePaymentService).findOldestNotAuthorized(userId, initiativeId);
        verifyNoMoreInteractions(barCodePaymentService);
    }

    @Test
    void retrievePaymentV2_defaultOldestMode_ok() throws Exception {
        String userId = "USER_ID";
        String initiativeId = "INITIATIVE_ID";
        TransactionBarCodeResponse txrResponse = TransactionBarCodeResponseFaker.mockInstance(1);
        when(barCodePaymentService.findNotAuthorized(userId, initiativeId, "OLDEST")).thenReturn(txrResponse);

        MvcResult result = mockMvc.perform(
                get("/idpay/payment/initiatives/{initiativeId}/bar-code", initiativeId)
                        .header("X-API-Version", "v2")
                        .header("x-user-id", userId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
        ).andExpect(status().isOk()).andReturn();

        TransactionBarCodeResponse resultResponse = objectMapper.readValue(
                result.getResponse().getContentAsString(),
                TransactionBarCodeResponse.class);

        Assertions.assertNotNull(resultResponse);
        Assertions.assertEquals(txrResponse.getId(), resultResponse.getId());
    }

    @Test
    void retrievePaymentV2_latestMode_ok() throws Exception {
        String userId = "USER_ID";
        String initiativeId = "INITIATIVE_ID";
        TransactionBarCodeResponse txrResponse = TransactionBarCodeResponseFaker.mockInstance(1);
        when(barCodePaymentService.findNotAuthorized(userId, initiativeId, "LATEST")).thenReturn(txrResponse);

        MvcResult result = mockMvc.perform(
                get("/idpay/payment/initiatives/{initiativeId}/bar-code", initiativeId)
                        .param("mode", "LATEST")
                        .header("X-API-Version", "v2")
                        .header("x-user-id", userId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
        ).andExpect(status().isOk()).andReturn();

        TransactionBarCodeResponse resultResponse = objectMapper.readValue(
                result.getResponse().getContentAsString(),
                TransactionBarCodeResponse.class);

        Assertions.assertNotNull(resultResponse);
        Assertions.assertEquals(txrResponse.getId(), resultResponse.getId());
    }

    @Test
    void retrievePaymentV2_invalidMode_ko() throws Exception {
        when(barCodePaymentService.findNotAuthorized("USER_ID", "INITIATIVE_ID", "INVALID"))
                .thenThrow(new TransactionInvalidException(
                        ExceptionCode.PAYMENT_INVALID_REQUEST,
                        "Unsupported mode parameter for barcode retrieve"));

        mockMvc.perform(
                        get("/idpay/payment/initiatives/{initiativeId}/bar-code", "INITIATIVE_ID")
                                .param("mode", "INVALID")
                                .header("X-API-Version", "v2")
                                .header("x-user-id", "USER_ID")
                                .contentType(MediaType.APPLICATION_JSON)
                                .accept(MediaType.APPLICATION_JSON)
                ).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ExceptionCode.PAYMENT_INVALID_REQUEST))
                .andExpect(jsonPath("$.message").value("Unsupported mode parameter for barcode retrieve"));
    }

    @Test
    void retrievePaymentV2_emptyMode_ko() throws Exception {
        // ?mode= must not fall back to OLDEST: the empty value reaches validation and is rejected
        when(barCodePaymentService.findNotAuthorized("USER_ID", "INITIATIVE_ID", ""))
                .thenThrow(new TransactionInvalidException(
                        ExceptionCode.PAYMENT_INVALID_REQUEST,
                        "Unsupported mode parameter for barcode retrieve"));

        mockMvc.perform(
                        get("/idpay/payment/initiatives/{initiativeId}/bar-code", "INITIATIVE_ID")
                                .param("mode", "")
                                .header("X-API-Version", "v2")
                                .header("x-user-id", "USER_ID")
                                .contentType(MediaType.APPLICATION_JSON)
                                .accept(MediaType.APPLICATION_JSON)
                ).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ExceptionCode.PAYMENT_INVALID_REQUEST))
                .andExpect(jsonPath("$.message").value("Unsupported mode parameter for barcode retrieve"));

        verify(barCodePaymentService, never()).findNotAuthorized("USER_ID", "INITIATIVE_ID", "OLDEST");
    }

    @ParameterizedTest
    @ValueSource(strings = {"v3", "", "v1,v2"})
    void retrievePayment_rejectsUnsupportedVersion(String apiVersion) throws Exception {
        mockMvc.perform(
                        get("/idpay/payment/initiatives/{initiativeId}/bar-code", "INITIATIVE_ID")
                                .header("X-API-Version", apiVersion)
                                .header("x-user-id", "USER_ID")
                                .contentType(MediaType.APPLICATION_JSON)
                                .accept(MediaType.APPLICATION_JSON)
                ).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ExceptionCode.PAYMENT_INVALID_REQUEST))
                .andExpect(jsonPath("$.message").value("Unsupported X-API-Version for barcode retrieve"));

        verifyNoInteractions(barCodePaymentService);
    }

    @Test
    void retrievePayment_rejectsRepeatedVersionHeader() throws Exception {
        mockMvc.perform(
                        get("/idpay/payment/initiatives/{initiativeId}/bar-code", "INITIATIVE_ID")
                                .header("X-API-Version", "v2", "v1")
                                .header("x-user-id", "USER_ID")
                                .contentType(MediaType.APPLICATION_JSON)
                                .accept(MediaType.APPLICATION_JSON)
                ).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ExceptionCode.PAYMENT_INVALID_REQUEST))
                .andExpect(jsonPath("$.message").value("Unsupported X-API-Version for barcode retrieve"));

        verifyNoInteractions(barCodePaymentService);
    }

    @Test
    void createExtendedransaction() throws Exception {
        TransactionBarCodeCreationRequest trxCreationReq = TransactionBarCodeCreationRequestFaker.mockInstance(1);

        TransactionBarCodeResponse txrResponse = TransactionBarCodeResponseFaker.mockInstance(1);
        when(barCodePaymentService.createExtendedTransaction(trxCreationReq, "USER_ID")).thenReturn(txrResponse);

        MvcResult result = mockMvc.perform(
                post("/idpay/payment/bar-code/extended")
                        .header("x-user-id", "USER_ID")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(trxCreationReq))
        ).andExpect(status().isCreated()).andReturn();

        TransactionBarCodeResponse resultResponse = objectMapper.readValue(
                result.getResponse().getContentAsString(),
                TransactionBarCodeResponse.class);

        Assertions.assertNotNull(resultResponse);
        Assertions.assertEquals(txrResponse.getId(), resultResponse.getId());
    }

    @Test
    void downloadBarcode_ok() throws Exception {
        String initiativeId = "INITIATIVE_ID";
        String trxCode = "TRX123";
        String userId = "USER_42";
        String username = "Giovanna Beltramin";
        String fiscalCode = "BLTGVN78A52C409X";

        byte[] expectedPdfBytes = new byte[]{1, 2, 3, 4, 5};
        String base64 = Base64.getEncoder().encodeToString(expectedPdfBytes);
        ReportDTO report = ReportDTO.builder().data(base64).build();

        when(pdfService.create(initiativeId, trxCode, userId, username, fiscalCode)).thenReturn(report);

        MvcResult result = mockMvc.perform(
                get("/idpay/payment/initiatives/{initiativeId}/bar-code/{trxCode}/pdf", initiativeId, trxCode)
                        .header("x-user-id", userId)
                        .header("X-Username", username)
                        .header("X-Fiscal-Code", fiscalCode)

        ).andExpect(status().isOk()).andReturn();

        String contentType = result.getResponse().getContentType();
        assertNotNull(contentType, "Content-Type mancante");
        assertTrue(contentType.startsWith(MediaType.APPLICATION_JSON_VALUE),
                "Content-Type atteso application/json ma trovato: " + contentType);

        String cd = result.getResponse().getHeader("Content-Disposition");
        assertNotNull(cd, "Content-Disposition mancante");
        String cdLower = cd.toLowerCase();
        assertTrue(cdLower.contains("inline"), "Content-Disposition non contiene 'inline': " + cd);
        assertTrue(cd.contains("barcode_" + trxCode + ".pdf"),
                "Content-Disposition non contiene il filename atteso: " + cd);

        assertEquals("no-store", result.getResponse().getHeader("Cache-Control"));

        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode json = objectMapper.readTree(body);
        assertTrue(json.hasNonNull("data"), "Campo 'data' assente nel body");

        verify(pdfService).create(initiativeId, trxCode, userId, username, fiscalCode);
        verifyNoMoreInteractions(pdfService);
    }

    @Test
    void downloadBarcode_errorFromService_returns5xx() throws Exception {
        String initiativeId = "INITIATIVE_ID";
        String trxCode = "TRX123";
        String userId = "USER_42";
        String username = "Giovanna Beltramin";
        String fiscalCode = "BLTGVN78A52C409X";

        when(pdfService.create(initiativeId, trxCode, userId, username, fiscalCode))
                .thenThrow(new IllegalStateException("pdf generation failed"));

        mockMvc.perform(
                get("/idpay/payment/initiatives/{initiativeId}/bar-code/{trxCode}/pdf", initiativeId, trxCode)
                        .header("x-user-id", userId)
                        .header("X-Username", username)
                        .header("X-Fiscal-Code", fiscalCode)
                        .accept(MediaType.TEXT_PLAIN)
        ).andExpect(status().is5xxServerError());
    }

    @Test
    void downloadBarcode_missingUserIdHeader_returns400() throws Exception {
        String initiativeId = "INITIATIVE_ID";
        String trxCode = "TRX123";

        mockMvc.perform(
                get("/idpay/payment/initiatives/{initiativeId}/bar-code/{trxCode}/pdf", initiativeId, trxCode)
                        .accept(MediaType.TEXT_PLAIN)
        ).andExpect(status().isBadRequest());
    }

    @Test
    void downloadPreviewBarcode_ok() throws Exception {
        String initiativeId = "INITIATIVE_ID";
        String transactionId = "TRX_ID";

        ReportDTOWithTrxCode reportDTO = ReportDTOWithTrxCode.builder()
                .trxCode("TRX_CODE")
                .data(Base64.getEncoder().encodeToString(new byte[]{1, 2, 3}))
                .build();

        when(pdfService.createPreauthPdf(initiativeId, transactionId)).thenReturn(reportDTO);

        MvcResult result = mockMvc.perform(
                get("/idpay/payment/initiatives/{initiativeId}/transactions/{transactionId}/preview-pdf", initiativeId, transactionId)
                        .accept(MediaType.APPLICATION_JSON)
        ).andExpect(status().isOk()).andReturn();

        ReportDTOWithTrxCode actual = objectMapper.readValue(result.getResponse().getContentAsString(), ReportDTOWithTrxCode.class);
        assertEquals("TRX_CODE", actual.getTrxCode());
        verify(pdfService).createPreauthPdf(initiativeId, transactionId);
    }

    private static PreviewPaymentResultDTO buildPreviewPaymentResult(Map<String, String> additionalProperties) {
        return PreviewPaymentResultDTO.builder()
                .trxCode("trxCode")
                .trxDate(OffsetDateTime.now(ZoneId.of("Europe/Rome")))
                .trxEndDate(OffsetDateTime.parse("2026-12-10T16:00:00+01:00"))
                .status(SyncTrxStatus.AUTHORIZED)
                .originalAmountCents(700L)
                .rewardCents(100L)
                .residualAmountCents(600L)
                .userId("userId")
                .additionalProperties(additionalProperties)
                .extendedAuthorization(false)
                .build();
    }
}
