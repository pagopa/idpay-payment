package it.gov.pagopa.payment.service.pdf;

import com.itextpdf.barcodes.Barcode128;
import com.itextpdf.html2pdf.ConverterProperties;
import com.itextpdf.html2pdf.HtmlConverter;
import com.itextpdf.kernel.colors.Color;
import com.itextpdf.kernel.font.PdfFont;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.layout.borders.Border;
import com.itextpdf.layout.element.*;
import com.itextpdf.layout.properties.HorizontalAlignment;
import com.itextpdf.layout.properties.TextAlignment;
import com.itextpdf.layout.properties.UnitValue;
import com.itextpdf.layout.properties.VerticalAlignment;
import freemarker.cache.ClassTemplateLoader;
import freemarker.template.Configuration;
import freemarker.template.Template;
import freemarker.template.TemplateException;
import it.gov.pagopa.common.utils.CommonUtilities;
import it.gov.pagopa.payment.connector.decrypt.DecryptRestConnector;
import it.gov.pagopa.payment.dto.ReportDTO;
import it.gov.pagopa.payment.dto.ReportDTOWithTrxCode;
import it.gov.pagopa.payment.dto.barcode.TransactionBarCodeResponse;
import it.gov.pagopa.payment.entity.Transaction;
import it.gov.pagopa.payment.exception.custom.InitiativeNotfoundException;
import it.gov.pagopa.payment.exception.custom.PdfGenerationException;
import it.gov.pagopa.payment.exception.custom.TransactionNotFoundOrExpiredException;
import it.gov.pagopa.payment.model.InitiativeConfig;
import it.gov.pagopa.payment.model.RewardRule;
import it.gov.pagopa.payment.repository.RewardRuleRepository;
import it.gov.pagopa.payment.repository.TransactionRepository;
import it.gov.pagopa.payment.service.payment.BarCodePaymentService;
import it.gov.pagopa.payment.utils.PdfUtils;
import it.gov.pagopa.payment.utils.Utilities;
import lombok.Builder;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
public class PdfServiceImpl implements PdfService {

    private final BarCodePaymentService barCodePaymentService;
    private final TransactionRepository transactionRepository;
    private final RewardRuleRepository rewardRuleRepository;
    private final DecryptRestConnector decryptRestConnector;
    private final ResourceLoader resourceLoader;
    private final Configuration freemarkerConfiguration;


    private final String font;
    private final String logoMimit;
    private final String logoPari;
    private final long logoCacheTtlMinutes;

    private final Map<String, CachedLogo> logoCache = new ConcurrentHashMap<>();

    private record CachedLogo(String base64Image, long expireAtMillis) {
        boolean isExpired() {
            return System.currentTimeMillis() > expireAtMillis;
        }
    }


    private static final String LABEL_BARCODE = "Codice a barre";
    private static final String VOUCHER_TEMPLATE_BASE_PATH = "classpath:pdf/voucher/%s/";
    private static final String VOUCHER_TEMPLATE_FILE = "voucher.html";
    private static final String PREAUTH_TEMPLATE_FILE = "preauth.html";

    public PdfServiceImpl(
            BarCodePaymentService barCodePaymentService,
            TransactionRepository transactionRepository,
            RewardRuleRepository rewardRuleRepository,
            DecryptRestConnector decryptRestConnector,
            ResourceLoader resourceLoader,
            Configuration freemarkerConfiguration,
            @Value("${pdf.font}") String font,
            @Value("${pdf.logoMimit}") String logoMimit,
            @Value("${pdf.logoPari}") String logoPari,
            @Value("${pdf.logoCacheTtlMinutes}") long logoCacheTtlMinutes
    ) {
        this.barCodePaymentService = barCodePaymentService;
        this.transactionRepository = transactionRepository;
        this.rewardRuleRepository = rewardRuleRepository;
        this.decryptRestConnector = decryptRestConnector;
        this.resourceLoader = resourceLoader;
        if (freemarkerConfiguration != null) {
            this.freemarkerConfiguration = (Configuration) freemarkerConfiguration.clone();
            this.freemarkerConfiguration.setTemplateLoader(new ClassTemplateLoader(PdfServiceImpl.class, "/pdf"));
        } else {
            this.freemarkerConfiguration = null;
        }
        this.font = font;
        this.logoMimit = logoMimit;
        this.logoPari = logoPari;
        this.logoCacheTtlMinutes = logoCacheTtlMinutes;
    }

    /**
     * Genera il PDF del bonus elettrodomestici con intestazione, dati del beneficiario,
     * dettagli del bonus, codice a barre e istruzioni d'uso.
     *
     * @param initiativeId id dell'iniziativa
     * @param trxCode      codice della transazione
     * @param userId       id utente
     * @param username     nominativo intestatario
     * @param fiscalCode   codice fiscale intestatario
     * @return ReportDTO con il PDF codificato Base64
     */

    @Override
    public ReportDTO create(String initiativeId, String trxCode, String userId, String username, String fiscalCode) {

        ByteArrayOutputStream baos = new ByteArrayOutputStream();

        try {
            // retrieve transaction data
            PdfTransactionData transactionData = getPdfTransactionData(initiativeId, trxCode, userId, username, fiscalCode);

            // retrieve template
            InitiativeData initiativeData = getInitiativeData(initiativeId);
            String voucherTemplateName = initiativeData.getVoucherTemplateName();

            String templatePath = String.format(VOUCHER_TEMPLATE_BASE_PATH, voucherTemplateName) + VOUCHER_TEMPLATE_FILE;
            Resource templateResource = resourceLoader.getResource(templatePath);
            if (!templateResource.exists()) {
                log.error("Voucher template voucher.html not found at path {} for initiativeId={}, trxCode={}, userId={}",
                        templatePath,
                        Utilities.sanitizeString(initiativeId),
                        Utilities.sanitizeString(trxCode),
                        Utilities.sanitizeString(userId));

                throw new PdfGenerationException("Voucher template voucher.html not found at path %s"
                        .formatted(templatePath), true, null);
            }

            Map<String, Object> model = new HashMap<>();
            model.put("transaction", transactionData);
            model.put("initiative", initiativeData);

            // 6. Rendering template HTML
            Template template = freemarkerConfiguration.getTemplate(String.format("voucher/%s/" + VOUCHER_TEMPLATE_FILE, voucherTemplateName));
            StringWriter htmlWriter = new StringWriter();

            template.process(model, htmlWriter);
            String html = htmlWriter.toString();

            // 7. Base URI per risorse template
            String baseUri = resourceLoader
                            .getResource(String.format(VOUCHER_TEMPLATE_BASE_PATH, voucherTemplateName))
                            .getURL()
                            .toExternalForm();

            ConverterProperties converterProperties = new ConverterProperties();
            converterProperties.setBaseUri(baseUri);

            // 8. HTML -> PDF
            HtmlConverter.convertToPdf(html, baos, converterProperties);

        } catch (IOException |
                 TemplateException |
                 RuntimeException e) {

            log.error("Error while generating PDF HTML (initiativeId={}, trxCode={}, userId={})",
                    Utilities.sanitizeString(initiativeId),
                    Utilities.sanitizeString(trxCode),
                    Utilities.sanitizeString(userId),
                    e
            );

            throw new PdfGenerationException("Error while generating PDF HTML", true, e);
        }

        return ReportDTO.builder()
                .data(Base64.getEncoder().encodeToString(baos.toByteArray()))
                .build();

    }

    private PdfTransactionData getPdfTransactionData(String initiativeId, String trxCode, String userId, String username, String fiscalCode) {
        TransactionBarCodeResponse trx = barCodePaymentService.retriveActiveVoucher(initiativeId, trxCode, userId);
        LocalDate createdDate = Utilities.getLocalDate(trx.getTrxDate());
        LocalDate validUntil  = Utilities.getLocalDate(trx.getTrxEndDate());
        BigDecimal amount     = CommonUtilities.centsToEuro(trx.getVoucherAmountCents());
        String cf = getCf(userId, fiscalCode);
        String codeImage = PdfUtils.generateVoucherBarcode128Base64(trx.getTrxCode());

        return PdfTransactionData.builder()
                .beneficiary(username)
                .fiscalCode(cf)
                .createdDate(PdfUtils.formatDateIt(createdDate))
                .validUntil(PdfUtils.formatDateIt(validUntil))
                .amount(PdfUtils.formatCurrencyIt(amount))
                .barcodeTrxCode(trx.getTrxCode())
                .trxCode(trx.getTrxCode())
                .codeImage(codeImage)
                .initiativeName(trx.getInitiativeName())
                .build();
    }

    private InitiativeData getInitiativeData(String initiativeId){
        InitiativeConfig initiativeConfig = rewardRuleRepository.findById(initiativeId).map(RewardRule::getInitiativeConfig).orElse(null);

        if(initiativeConfig == null) {
            throw new InitiativeNotfoundException("The initiative with id [%s] is not found".formatted(initiativeId));
        }

        String initiativeLogo = getCachedLogo(initiativeConfig.getPdfLogoURL());
        return InitiativeData.builder()
                .voucherTemplateName(initiativeConfig.getPdfVoucherTemplate() != null ? initiativeConfig.getPdfVoucherTemplate() : "DEFAULT")
                .logoImage(initiativeLogo)
                .build();
    }

    private String getCachedLogo(String logoUrl) {
        if (logoUrl == null || logoUrl.isBlank()) {
            return null;
        }

        CachedLogo cached = logoCache.get(logoUrl);
        if (cached != null && !cached.isExpired()) {
            return cached.base64Image();
        }

        String base64 = PdfUtils.loadAndEncodeBase64(logoUrl, resourceLoader);
        if (base64 != null) {
            long expireAt = System.currentTimeMillis() + (logoCacheTtlMinutes * 60 * 1000L);
            logoCache.put(logoUrl, new CachedLogo(base64, expireAt));
        }
        return base64;
    }

    @Override
    public ReportDTOWithTrxCode createPreauthPdf(String initiativeId, String transactionId) {

        ByteArrayOutputStream baos = new ByteArrayOutputStream();

        try {
            // Retrieve transaction data
            PreauthPdfTransactionData transactionData = getPreauthPdfTransactionData(initiativeId, transactionId);

            // Retrieve template
            InitiativeData initiativeData = getInitiativeData(initiativeId);
            String voucherTemplateName = initiativeData.getVoucherTemplateName();

            String templatePath = String.format(VOUCHER_TEMPLATE_BASE_PATH, voucherTemplateName) + PREAUTH_TEMPLATE_FILE;
            Resource templateResource = resourceLoader.getResource(templatePath);
            if (!templateResource.exists()) {
                log.error("Preauth template preauth.html not found at path {} for initiativeId={}, transactionId={}",
                        templatePath,
                        Utilities.sanitizeString(initiativeId),
                        Utilities.sanitizeString(transactionId));

                throw new PdfGenerationException("Preauth template preauth.html not found at path %s"
                        .formatted(templatePath), true, null);
            }

            Map<String, Object> model = new HashMap<>();
            model.put("transaction", transactionData);
            model.put("initiative", initiativeData);

            // Rendering template HTML
            Template template = freemarkerConfiguration.getTemplate(String.format("voucher/%s/" + PREAUTH_TEMPLATE_FILE, voucherTemplateName));
            StringWriter htmlWriter = new StringWriter();

            template.process(model, htmlWriter);
            String html = htmlWriter.toString();

            // Base URI per risorse template
            String baseUri = resourceLoader
                    .getResource(String.format(VOUCHER_TEMPLATE_BASE_PATH, voucherTemplateName))
                    .getURL()
                    .toExternalForm();

            ConverterProperties converterProperties = new ConverterProperties();
            converterProperties.setBaseUri(baseUri);

            // HTML -> PDF
            HtmlConverter.convertToPdf(html, baos, converterProperties);

            return ReportDTOWithTrxCode.builder()
                    .data(Base64.getEncoder().encodeToString(baos.toByteArray()))
                    .trxCode(transactionData.getTrxCode())
                    .build();

        } catch (IOException | TemplateException | RuntimeException e) {

            if (e instanceof TransactionNotFoundOrExpiredException || e instanceof InitiativeNotfoundException) {

                log.error("Error while generating PDF HTML (initiativeId={}, transactionId={})",
                        Utilities.sanitizeString(initiativeId),
                        Utilities.sanitizeString(transactionId),
                        e
                );
                try {
                    throw e;
                } catch (IOException | TemplateException _) {
                    throw new PdfGenerationException("Error while generating PDF HTML", true, e);
                }
            }

            log.error("Error while generating PDF HTML (initiativeId={}, transactionId={})",
                    Utilities.sanitizeString(initiativeId),
                    Utilities.sanitizeString(transactionId),
                    e
            );
            throw new PdfGenerationException("Error while generating PDF HTML", true, e);
        }
    }

    private PreauthPdfTransactionData getPreauthPdfTransactionData(String initiativeId, String transactionId) {
        Optional<Transaction> optionalTransaction = transactionRepository.findById(transactionId);

        // Controllo presenza transazione
        if (optionalTransaction.isEmpty()) {
            throw new TransactionNotFoundOrExpiredException("Cannot find transaction with transactionId [%s]".formatted(transactionId));
        }
        Transaction transaction = optionalTransaction.get();

        // Controllo coerenza initiativeId
        if (!Objects.equals(transaction.getInitiativeId(), initiativeId)) {
            throw new InitiativeNotfoundException(
                    "The initiative with id [%s] associated to the transaction is not equal to the initiative with id [%s]"
                            .formatted(transaction.getInitiativeId(), initiativeId));
        }

        // Recupero dati comuni transazione
        LocalDate createdDate = Utilities.getLocalDate(transaction.getTrxDate());
        String fiscalCode = decryptRestConnector.getPiiByToken(transaction.getUserId()).getPii();

        // Campi importo
        BigDecimal discount = CommonUtilities.centsToEuro(transaction.getRewardCents());
        BigDecimal total = CommonUtilities.centsToEuro(transaction.getEffectiveAmountCents());
        BigDecimal residualAmount = total.subtract(discount);

        /*
            Campi barcode
                - discountBarcodeImage: "#.##" da commit 14/11/2025
                - totalBarcodeImage: "#,##" da commit 29/10/2025
                - residualAmountBarcodeImage: "#,##" da commit 29/10/2025
         */
        String discountBarcodeImage = PdfUtils.generatePreauthBarcode128Base64(String.valueOf(discount));
        String totalBarcodeImage = PdfUtils.generatePreauthBarcode128Base64(String.valueOf(total).replace(".", ","));
        String residualAmountBarcodeImage = PdfUtils.generatePreauthBarcode128Base64(String.valueOf(residualAmount).replace(".", ","));
        String fiscalCodeBarcodeImage = PdfUtils.generatePreauthBarcode128Base64(fiscalCode);
        String trxCodeBarcodeImage = PdfUtils.generatePreauthBarcode128Base64(transaction.getTrxCode());

        PreauthPdfTransactionData.PreauthPdfTransactionDataBuilder dataBuilder = PreauthPdfTransactionData.builder()
                .createdDate(PdfUtils.formatDateIt(createdDate))
                .discount(PdfUtils.formatCurrencyIt(discount))
                .discountBarcodeImage(discountBarcodeImage)
                .fiscalCode(fiscalCode)
                .fiscalCodeBarcodeImage(fiscalCodeBarcodeImage)
                .residualAmount(PdfUtils.formatCurrencyIt(residualAmount))
                .residualAmountBarcodeImage(residualAmountBarcodeImage)
                .total(PdfUtils.formatCurrencyIt(total))
                .totalBarcodeImage(totalBarcodeImage)
                .transactionId(transactionId)
                .trxCode(transaction.getTrxCode())
                .trxCodeBarcodeImage(trxCodeBarcodeImage)
                .initiativeName(transaction.getInitiativeName());

        /*
            Campi aggiuntivi per le iniziative
                - productName: nome prodotto
                    - BEL25, DEC26
                - productGtin: codice GTIN prodotto
                    - BEL25, DEC26
         */
        if (transaction.getAdditionalProperties() != null && !transaction.getAdditionalProperties().isEmpty()) {
            String productName = transaction.getAdditionalProperties().get("productName");
            String productGtin = transaction.getAdditionalProperties().get("productGtin");

            dataBuilder
                    .productName(productName)
                    .productGtin(productGtin);
        }

        return dataBuilder.build();
    }

    /**
     * Crea l'header compatto con logo MIMIT e testo ministeriale.
     */
    private BlockElement<?> buildHeader(PdfFont regular, PdfFont bold, Color textPrimary) {
        Table t = new Table(UnitValue.createPercentArray(new float[]{0.55f, 5.45f}))
                .useAllAvailableWidth()
                .setBorder(Border.NO_BORDER)
                .setVerticalAlignment(VerticalAlignment.MIDDLE);

        Image logo = PdfUtils.loadImageOrNull(this.logoMimit, 0, resourceLoader);
        Cell logoCell = new Cell().setBorder(Border.NO_BORDER).setPadding(0);
        if (logo != null) {
            logo.setAutoScale(false).scaleToFit(45, 45).setHorizontalAlignment(HorizontalAlignment.LEFT);
            logoCell.add(logo);
        }
        t.addCell(logoCell);

        Div textWrap = new Div().setMargin(0).setPadding(0);
        textWrap.add(new Paragraph("BONUS ELETTRODOMESTICI")
                .setFont(bold).setFontSize(12).setFontColor(textPrimary)
                .setMarginTop(0).setMarginBottom(2));
        textWrap.add(new Paragraph("Ministero delle Imprese e del Made in Italy")
                .setFont(regular).setFontSize(10).setFontColor(textPrimary)
                .setMargin(0));

        Cell textCell = new Cell()
                .setBorder(Border.NO_BORDER)
                .setVerticalAlignment(VerticalAlignment.MIDDLE)
                .setPadding(0).setPaddingLeft(6);
        textCell.add(textWrap);
        t.addCell(textCell);

        return t.setMarginBottom(6);
    }

    private BlockElement<?> buildNotes(String transactionId, PdfFont regular, Color textSecondary) {

        Table t = new Table(UnitValue.createPercentArray(new float[]{0.75f, 0.25f})).useAllAvailableWidth();

        Div left = new Div();
        left.add(PdfUtils.smallLabelOriginalCase("Note:", regular, textSecondary).setFontSize(8));
        left.add(PdfUtils.smallLabelOriginalCase("ID transazione: " + transactionId, regular, textSecondary).setFontSize(8));

        t.addCell(PdfUtils.noBorderCell(left));
        return t.setMarginBottom(6);
    }

    /**
     * Crea la riga con codice sconto.
     */
    private BlockElement<?> buildDiscountRow(PdfDocument pdf, BigDecimal importoSconto,
                                             PdfFont regular, PdfFont bold, Color textPrimary, Color textSecondary) {

        Table t = new Table(UnitValue.createPercentArray(new float[]{1, 1})).useAllAvailableWidth();

        Div left = new Div();
        t.addCell(PdfUtils.noBorderCell(left));

        Barcode128 barcode = new Barcode128(pdf);
        barcode.setCodeType(Barcode128.CODE128);
        barcode.setCode(String.valueOf(importoSconto));
        barcode.setFont(null);
        barcode.setSize(0f);
        barcode.setBaseline(0f);
        barcode.setBarHeight(25.5F);

        Image barcodeImg = new Image(barcode.createFormXObject(pdf));
        barcodeImg.setAutoScale(false);
        barcodeImg.setHorizontalAlignment(HorizontalAlignment.LEFT);

        Div right = new Div();
        right.add(PdfUtils.smallLabelOriginalCase("Sconto", regular, textSecondary).setMarginTop(25f));
        right.add(new Paragraph(PdfUtils.formatCurrencyIt(importoSconto)).setFont(bold).setFontSize(20).setFontColor(textPrimary).setMarginBottom(6).setMarginTop(-5));
        right.add(new Paragraph(LABEL_BARCODE)
                .setFont(regular)
                .setFontSize(8)
                .setFontColor(textSecondary)
                .setTextAlignment(TextAlignment.LEFT)
                .setMarginTop(5)
                .setMarginBottom(6));
        right.add(barcodeImg.setMarginTop(2));
        t.addCell(PdfUtils.noBorderCell(right));

        return t.setMarginBottom(6);
    }


    /**
     * Costruisce la cella sinistra del dettaglio prodotto
     */
    private Cell buildProductDetailsLeftCell(String prodotto, LocalDate dataDiEmissione, String productGtin,
                                             PdfFont regular, PdfFont bold, Color textPrimary, Color textSecondary) {
        Div left = new Div();
        left.add(new Paragraph("COSA STAI ACQUISTANDO").setFont(bold).setFontSize(11).setFontColor(textPrimary).setMarginBottom(10));
        left.add(PdfUtils.smallLabelOriginalCase("Prodotto", regular, textSecondary));
        left.add(new Paragraph(prodotto).setFont(bold).setFontSize(12).setMarginBottom(10));
        left.add(PdfUtils.smallLabelOriginalCase("Data di emissione", regular, textSecondary));
        left.add(new Paragraph(PdfUtils.formatDateIt(dataDiEmissione)).setFont(bold).setFontSize(12));
        left.add(PdfUtils.smallLabelOriginalCase("GTIN prodotto", regular, textSecondary));
        left.add(new Paragraph(productGtin.toUpperCase()).setFont(bold).setFontSize(12));

        return PdfUtils.noBorderCell(left);
    }

    /**
     * Costruisce la cella destra del dettaglio prodotto
     */
    private Cell buildProductDetailsRightCell(PdfDocument pdf, BigDecimal importo, BigDecimal spesaFinale,
                                              PdfFont regular, PdfFont bold, Color textPrimary, Color textSecondary) {
        Div right = new Div();
        right.add(new Paragraph().setHeight(15));
        right.add(PdfUtils.smallLabelOriginalCase("Importo da scontare", regular, textSecondary));
        right.add(new Paragraph(PdfUtils.formatCurrencyIt(importo)).setFont(bold).setFontSize(20).setFontColor(textPrimary).setMarginBottom(-5).setMarginTop(-5));

        // Adjust decimal to italian currency format and add barcode
        addProductBarcodeDiv(pdf, importo.toString().replace(".", ","), right, textSecondary, regular);

        right.add(PdfUtils.smallLabelOriginalCase("Spesa finale", regular, textSecondary).setMarginTop(18));
        right.add(new Paragraph(PdfUtils.formatCurrencyIt(spesaFinale)).setFont(bold).setFontSize(20).setFontColor(textPrimary).setMarginBottom(-5).setMarginTop(-5));

        // Adjust decimal to italian currency format and add barcode
        addProductBarcodeDiv(pdf, spesaFinale.toString().replace(".", ","), right, textSecondary, regular);

        return PdfUtils.noBorderCell(right);
    }

    /**
     * Aggiunge ad un blocco il codice a barre del prodotto
     */
    private void addProductBarcodeDiv(PdfDocument pdf, String productGtin, Div div, Color textSecondary, PdfFont regular) {

        div.add(new Paragraph(LABEL_BARCODE)
                .setFont(regular)
                .setFontSize(8)
                .setFontColor(textSecondary)
                .setTextAlignment(TextAlignment.LEFT)
                .setMarginTop(10)
                .setMarginBottom(6));

        Barcode128 barcode = new Barcode128(pdf);
        barcode.setCodeType(Barcode128.CODE128);
        barcode.setCode(productGtin);
        barcode.setFont(null);
        barcode.setSize(0f);
        barcode.setBaseline(0f);
        barcode.setBarHeight(25.5F);

        Image barcodeImg = new Image(barcode.createFormXObject(pdf));
        barcodeImg.setAutoScale(false);
        barcodeImg.setHorizontalAlignment(HorizontalAlignment.LEFT);
        div.add(barcodeImg.setMarginTop(2));
    }


    /**
     * Crea una cella codice a barre
     */
    private Cell buildBarcodeCell(PdfDocument pdf, String code, String title, PdfFont regular, Color textSecondary) {

        Div div = new Div();

        div.add(PdfUtils.smallLabelOriginalCase(title, regular, textSecondary));

        Barcode128 barcode = new Barcode128(pdf);
        barcode.setCodeType(Barcode128.CODE128);
        barcode.setCode(code);
        barcode.setFont(null);
        barcode.setSize(0f);
        barcode.setBaseline(0f);
        barcode.setBarHeight(25.5F);

        Image barcodeImg = new Image(barcode.createFormXObject(pdf));
        barcodeImg.setAutoScale(false);
        barcodeImg.setHorizontalAlignment(HorizontalAlignment.LEFT);
        div.add(barcodeImg.setMarginTop(2));

        div.add(new Paragraph(code.toUpperCase()).setFont(regular).setFontSize(12)).setMarginTop(20);

        return PdfUtils.noBorderCell(div);
    }


    /**
     * Crea la riga centrata "Powered by" con logo PARI.
     */
    private BlockElement<?> buildPoweredByPari(PdfFont regular, Color brandBlue) {
        Div box = new Div().setTextAlignment(TextAlignment.CENTER).setMarginTop(20);

        Image pari = PdfUtils.loadImageOrNull(logoPari, 0, resourceLoader);

        Table inline = new Table(new float[]{1, 1})
                .setBorder(Border.NO_BORDER)
                .setHorizontalAlignment(HorizontalAlignment.CENTER);

        Cell left = new Cell().setBorder(Border.NO_BORDER)
                .setVerticalAlignment(VerticalAlignment.MIDDLE)
                .setTextAlignment(TextAlignment.RIGHT)
                .setPadding(0).setPaddingRight(8);

        Cell right = new Cell().setBorder(Border.NO_BORDER)
                .setVerticalAlignment(VerticalAlignment.MIDDLE)
                .setTextAlignment(TextAlignment.LEFT)
                .setPadding(0);

        left.add(new Paragraph("Il Bonus Elettrodomestici è realizzato tramite").setFont(regular).setFontSize(10).setMargin(0));

        if (pari != null) {
            pari.setAutoScale(false).scaleToFit(80, 20);
            right.add(pari);
        } else {
            right.add(new Paragraph("PARI").setFont(regular).setFontSize(12).setFontColor(brandBlue).setMargin(0));
        }

        inline.addCell(left);
        inline.addCell(right);

        box.add(inline);
        return box;
    }

    /**
     * Recupero il cf tramite chiamata al decrypt
     */
    private String getCf(String userId, String fiscalCode) {
        return StringUtils.isNotBlank(fiscalCode) ? fiscalCode : decryptRestConnector.getPiiByToken(userId).getPii();
    }

    /**
     * Crea il paragrafo informativo finale su Pari/PagoPA.
     */
    private BlockElement<?> buildFooter(PdfFont bold, PdfFont regular, Color textSecondary) {
        return new Paragraph()
                .add(new Text("PARI ").setFont(bold))
                .add(new Text("è la piattaforma digitale, sviluppata da "))
                .add(new Text("PagoPA S.p.A").setFont(bold))
                .add(new Text(", che semplifica l'accesso a bonus e incentivi pubblici. La \npiattaforma permette di gestire tutti gli incentivi in un unico posto e di utilizzarli presso i commercianti convenzionati."))
                .setFont(regular)
                .setFontSize(9)
                .setFontColor(textSecondary)
                .setTextAlignment(TextAlignment.CENTER)
                .setMarginTop(24);
    }


    @Data
    @Builder
    public static class PdfTransactionData {
        private String beneficiary;
        private String fiscalCode;
        private String createdDate;
        private String validUntil;
        private String amount;
        private String barcodeTrxCode;
        private String trxCode;
        private String codeImage;
        private String initiativeName;
    }

    @Data
    @Builder
    public static class PreauthPdfTransactionData {
        private String createdDate; // Data di emissione
        private String discount; // Importo sconto (#,cc €)
        private String discountBarcodeImage; // Codice a barre importo sconto
        private String fiscalCode; // Codice fiscale beneficiario
        private String fiscalCodeBarcodeImage; // Codice a barre codice fiscale
        private String residualAmount; // Spesa finale (#,cc €)
        private String residualAmountBarcodeImage; // Codice a barre spesa finale
        private String total; // Importo da scontare (#,cc €)
        private String totalBarcodeImage; // Codice a barre importo da scontare
        private String transactionId; // Identificativo transazione
        private String trxCode; // Codice sconto (voucher)
        private String trxCodeBarcodeImage; // Codice a barre codice sconto (voucher)
        private String initiativeName; // Nome iniziativa
        private String productName; // Nome prodotto
        private String productGtin; // Codice GTIN prodotto
    }

    @Data
    @Builder
    public static class InitiativeData {
        private String voucherTemplateName;
        private String logoImage;

    }
}
