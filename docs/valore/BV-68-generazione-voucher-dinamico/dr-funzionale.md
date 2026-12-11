# Generazione voucher dinamico

Come cittadino, voglio generare da IO un voucher dell’importo che scelgo a partire dal mio Wallet, per poterlo usare per i miei acquisti.

Il ticket riguarda l’emissione del barcode standard da IO e la restituzione della durata quando il cittadino riapre il voucher attivo.

## Regole di emissione

1. Il cittadino indica in IO un [importo positivo in euro](guida-tecnica.md#api-io), ad esempio 10 € o 10,50 €. IO converte l’importo in centesimi interi e invia la richiesta con `X-API-Version: v2`.
2. Dopo i controlli previsti su iniziativa e Wallet, il sistema confronta l’importo con il [saldo disponibile](guida-tecnica.md#controllo-del-saldo). Per le richieste v2, se l’importo manca o l’iniziativa ha la [generazione dinamica disabilitata](guida-tecnica.md#configurazione-iniziativa), il voucher vale l’intero saldo disponibile. Le richieste v1 e quelle senza header continuano a emettere un voucher per il [budget iniziale assegnato](guida-tecnica.md#flussi-esistenti), che rimane anche il riferimento per il calcolo del saldo del Wallet.
3. Se l’importo richiesto in v2 rientra nel saldo, il sistema emette il barcode e [registra il valore emesso come `voucherAmountCents`](guida-tecnica.md#importo-sulla-transazione). La risposta v2 a IO riporta in centesimi il valore del voucher e il saldo letto dal Wallet in `residualBudgetCents`. L’emissione lascia il saldo disponibile.
4. La [durata del voucher standard](guida-tecnica.md#scadenza-del-voucher) si determina alla creazione. Se l’iniziativa ha una durata in minuti valida, questa si applica a tutte le richieste standard, a prescindere dalla versione o dall’importo. Negli altri casi si usa la durata standard d’ambiente. Quando il cittadino riapre il voucher, il [GET del barcode attivo](guida-tecnica.md#recupero-del-voucher-attivo) riporta la stessa durata totale e la scadenza salvata.

Il [voucher esteso di onboarding](guida-tecnica.md#flussi-esistenti) continua a essere emesso per l’importo assegnato all’onboarding.

## Esiti del POST di creazione

Gli esiti per gli importi si riferiscono alla versione v2.

| Condizione | Esito |
| --- | --- |
| Saldo di 40 €, richiesta di 10 € | `201`. Voucher da 10 € e saldo riportato di 40 €. |
| Saldo di 40 €, richiesta di 40 € | `201`. L’importo pari al saldo è ammesso. |
| Budget iniziale di 10 €, saldo di 5 €, richiesta di 6 € | `403 PAYMENT_VOUCHER_AMOUNT_EXCEEDS_BALANCE`. L’importo richiesto supera il saldo. |
| Saldo esaurito | `403 PAYMENT_BUDGET_EXHAUSTED`. |
| Importo pari a zero o negativo, con Wallet valido e saldo disponibile | `400 PAYMENT_AMOUNT_NOT_VALID`. |
| Valore in centesimi frazionario o in formato non valido nel payload API, con Wallet valido e saldo disponibile | `400 PAYMENT_INVALID_REQUEST`. |
| Versione API esplicita assente dal contratto | `400 PAYMENT_INVALID_REQUEST`. |

Il sistema restituisce gli [errori di importo e saldo](guida-tecnica.md#errori-del-post) prima di generare il barcode e salvare la transazione.

## Criteri di accettazione

- Con un saldo di 40 €, inserire 10 € in IO invia `1000` centesimi. Inserire 10,50 € invia `1050` centesimi. L’[importo registrato](guida-tecnica.md#importo-sulla-transazione) e quello restituito dall’API coincidono con il valore inviato.
- Ai limiti e agli errori della tabella corrispondono gli esiti indicati. Ogni richiesta rifiutata lascia invariato il numero di barcode e transazioni creati.
- Il POST e il GET riportano la stessa durata per il voucher appena emesso, sia con durata configurata sia con il default d’ambiente.
- Con 5 minuti configurati, il POST standard restituisce `trxExpirationSeconds = 300` in v1, in v2 e senza header, anche con importo omesso o generazione dinamica disabilitata.
- Con 10 € assegnati e 5 € disponibili, il POST v2 emette 5 € quando l’importo è omesso o la generazione dinamica è disabilitata. Il POST v1 e il POST senza header emettono 10 €. Le [verifiche di compatibilità](guida-tecnica.md#verifiche) coprono anche il voucher esteso da onboarding.
