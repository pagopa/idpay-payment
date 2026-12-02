# Generazione voucher dinamico

Come cittadino, voglio generare da IO un voucher dell’importo che scelgo a partire dal mio Wallet, per poterlo usare per i miei acquisti.

Il ticket riguarda l’emissione del barcode standard da IO, dalla richiesta di creazione al salvataggio del voucher e alla risposta del POST.

## Regole di emissione

1. Il cittadino indica in IO un [importo positivo in euro](guida-tecnica.md#api-io), ad esempio 10 € o 10,50 €. Prima di inviare la richiesta, IO converte l’importo in centesimi interi.
2. Dopo i controlli previsti su iniziativa e Wallet, il sistema confronta l’importo con il [saldo disponibile](guida-tecnica.md#controllo-del-saldo) al momento della richiesta. Se l’importo manca o l’iniziativa ha la [generazione dinamica disabilitata](guida-tecnica.md#configurazione-iniziativa), il valore del voucher standard è l’intero saldo disponibile. Il [budget iniziale assegnato](guida-tecnica.md#flussi-esistenti), introdotto con LTBE-149, resta il riferimento per il calcolo del saldo del Wallet.
3. Se l’importo rientra nel saldo, il sistema emette il barcode e [registra il valore emesso come `voucherAmountCents`](guida-tecnica.md#importo-sulla-transazione). La risposta API a IO riporta in centesimi il valore del voucher e il saldo letto dal Wallet in `residualBudgetCents`. L’emissione lascia il saldo disponibile.
4. La [scadenza del voucher dinamico](guida-tecnica.md#scadenza-del-voucher) si determina alla creazione. Si usa la durata in minuti configurata per l’iniziativa, con il valore standard d’ambiente come default.

Il [voucher esteso di onboarding](guida-tecnica.md#flussi-esistenti) continua a essere emesso per l’importo assegnato all’onboarding.

## Esiti del POST di creazione

| Condizione | Esito |
| --- | --- |
| Saldo di 40 €, richiesta di 10 € | `201`. Voucher da 10 € e saldo riportato di 40 €. |
| Saldo di 40 €, richiesta di 40 € | `201`. L’importo pari al saldo è ammesso. |
| Budget iniziale di 10 €, saldo di 5 €, richiesta di 6 € | `403 PAYMENT_VOUCHER_AMOUNT_EXCEEDS_BALANCE`. L’importo richiesto supera il saldo. |
| Saldo esaurito | `403 PAYMENT_BUDGET_EXHAUSTED`. |
| Importo pari a zero o negativo, con Wallet valido e saldo disponibile | `400 PAYMENT_AMOUNT_NOT_VALID`. |
| Valore in centesimi frazionario o in formato non valido nel payload API, con Wallet valido e saldo disponibile | `400 PAYMENT_INVALID_REQUEST`. |

Il sistema restituisce gli [errori di importo e saldo](guida-tecnica.md#errori-del-post) prima di generare il barcode e salvare la transazione.

## Criteri di accettazione

- Con un saldo di 40 €, inserire 10 € in IO invia `1000` centesimi. Inserire 10,50 € invia `1050` centesimi. L’[importo registrato](guida-tecnica.md#importo-sulla-transazione) e quello restituito dall’API coincidono con il valore inviato.
- Ai limiti e agli errori della tabella corrispondono gli esiti indicati. Ogni richiesta rifiutata lascia invariato il numero di barcode e transazioni creati.
- La durata restituita da IO corrisponde alla scadenza registrata, con durata configurata e con default d’ambiente.
- Con 10 € assegnati e 5 € disponibili, il voucher standard vale 5 € quando l’importo è omesso o la generazione dinamica è disabilitata. Le [verifiche di compatibilità](guida-tecnica.md#verifiche) coprono anche le richieste dei client esistenti e il voucher esteso da onboarding.
