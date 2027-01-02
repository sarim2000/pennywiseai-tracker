package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.ParsedTransaction

/**
 * Factory for creating bank-specific parsers based on SMS sender.
 */
object BankParserFactory {

    private val parsers = listOf(
        HDFCMutualFundParser(),  // HDFC Mutual Fund (must be before HDFCBankParser to avoid interception by HDFC's broad DLT pattern)
        NaviMutualFundParser(),  // Navi Mutual Fund (AMC SIP / unit-allotment SMS — NAVAMC sender)
        HDFCBankParser(),
        PayZappWalletParser(),  // HDFC PayZapp Wallet (India) — after HDFCBankParser so getParser(HDFC sender) stays HDFC; HDFC skips wallet bodies (#1678)
        NepalSBIBankParser(),      // Nepal SBI Bank (Nepal) — NSBI_ALERT (must be before SBIBankParser to avoid SBI-match on NSBI sender)
        SBIBankParser(),
        SaraswatBankParser(),
        DBSBankParser(),
        IndianBankParser(),
        FederalBankParser(),
        JuspayParser(),
        CashfreeParser(),  // Cashfree payment gateway (India) — grouped with other aggregators
        SliceParser(),
        PhonePeWalletParser(),  // PhonePe wallet (India); wallet messages only
        SuryodayBankParser(),  // Suryoday Small Finance Bank (India) — SSFBNK
        CredParser(),
        LazyPayParser(),
        UtkarshBankParser(),
        ICICIBankParser(),
        KarnatakaBankParser(),
        SVCBankParser(),  // SVC Co-operative Bank (India) (#928)
        TamilnadMercantileBankParser(),  // Tamilnad Mercantile Bank (India) (#917) — ahead of TTB, which used to claim any "TMB" sender
        KeralaGraminBankParser(),
        KeralaBankParser(),  // Kerala State Co-operative Bank (India) — KELBNK; distinct from Kerala Gramin (KGBANK)
        WBSCBLBankParser(),  // West Bengal State Co-operative Bank (India) — WBSCBL / WBCBL (#1770)
        IDBIBankParser(),
        JupiterBankParser(),
        AxisBankParser(),
        PNBBankParser(),
        PunjabSindBankParser(),  // Punjab & Sind Bank (India)
        CanaraBankParser(),
        BankOfBarodaParser(),
        BankOfIndiaParser(),
        JioPaymentsBankParser(),
        NSDLPaymentsBankParser(),  // NSDL Payments Bank (India) — legacy NSDLPB sender, rebranded to Jio Payments Bank
        JanaSmallFinanceBankParser(),  // Jana Small Finance Bank (India) — JANABK sender
        KotakBankParser(),
        IDFCFirstBankParser(),
        UnionBankParser(),
        HSBCBankParser(),
        CentralBankOfIndiaParser(),
        SouthIndianBankParser(),
        JKBankParser(),
        JioPayParser(),
        IPPBParser(),
        CityUnionBankParser(),
        IndianOverseasBankParser(),
        AirtelPaymentsBankParser(),
        IndusIndBankParser(),
        AMEXBankParser(),
        OneCardParser(),
        PluxeeBankParser(),  // Pluxee (India) — prepaid meal-benefit card (rebrand of Sodexo); PLUXEE DLT sender
        UCOBankParser(),
        AUBankParser(),
        YesBankParser(),
        BandhanBankParser(),
        ADCBParser(),  // Abu Dhabi Commercial Bank (UAE)
        FABParser(),  // First Abu Dhabi Bank (UAE)
        EmiratesNBDParser(),  // Emirates NBD Bank (UAE)
        EmiratesIslamicParser(),  // Emirates Islamic Bank (UAE)
        LivBankParser(),  // Liv Bank (UAE)
        CitiBankParser(),  // Citi Bank (USA)
        DiscoverCardParser(),  // Discover Card (USA)
        OldHickoryParser(),  // Old Hickory Credit Union (USA)
        LaxmiBankParser(),  // Laxmi Sunrise Bank (Nepal)
        CBEBankParser(),  // Commercial Bank of Ethiopia
        AltanaFCUParser(),  // Altana Federal Credit Union (USA) — must precede EverestBank, which greedily claims numeric senders
        StandardBankMozambiqueParser(),  // Standard Bank Mozambique — must precede EverestBank (shortcode 7832265 is a 7-digit numeric sender)
        EMolaParser(),  // eMola (Mozambique)
        MillenniumBimParser(),  // Millennium BIM (Mozambique)
        EverestBankParser(),  // Everest Bank (Nepal)
        BancolombiaParser(),  // Bancolombia (Colombia)
        BancoCuscatlanParser(),  // Banco Cuscatlan (El Salvador)
        BancoPromericaParser(),  // Banco Promerica (El Salvador) — must precede BancoAgricola: Promerica bodies
        // mention Transfer365, and Agricola claims the shared "Transfer365" sender (it gates its own parse()
        // on an "AGRICOLA" body marker, so a Transfer365-sender SMS from another bank falls through).
        BancoAgricolaParser(),  // Banco Agricola (El Salvador) — senders "Agricola" and "Transfer365"
        MashreqEgyptParser(),  // Mashreq Egypt / Mashreq NEO (Egypt) — sender "Mashreq NEO"; must precede
        // MashreqBankParser, which claims every "SHREQ" sender and would read these EGP messages as UAE ones.
        MashreqBankParser(),  // Mashreq Bank (UAE)
        CharlesSchwabParser(),  // Charles Schwab (USA)
        NavyFederalParser(),  // Navy Federal Credit Union (USA)
        AdelFiParser(),  // AdelFi Credit Union (USA)
        AlecuBankParser(),  // ALECU Credit Union (USA)
        BelarusbankParser(), // Belarusbank (Belarus)
        PriorbankParser(),  // Priorbank (Belarus)
        AlinmaBankParser(),  // Alinma Bank (Saudi Arabia)
        QNBParser(),  // QNB (Qatar) — sender "QNB"
        DohaBankParser(),  // Doha Bank (Qatar) — sender "DohaBank"
        NabilBankParser(),  // Nabil Bank (Nepal) — must be before NMBBankParser (NMB handles NABIL senders broadly)
        NMBTanzaniaParser(),  // NMB Bank Plc (Tanzania) — shares NMB sender with Nepal NMB; must precede it so content-aware dispatch tries TZS/Swahili first
        NMBBankParser(),  // NMB Bank / Nabil Bank (Nepal)
        ManjushreeFinanceParser(), // Manjushree Finance (Nepal)
        CitizensBankParser(),      // Citizens Bank International (Nepal) — CTZN_ALERT
        MachchhapuchreBankParser(),  // Machchhapuchchhre Bank (Nepal) — MBL_ALERT
        StandardCharteredNepalParser(),  // Standard Chartered Bank Nepal (Nepal) — SC_ALERT
        LumbiniBikashBankParser(),  // Lumbini Bikash Bank (Nepal) — LBBL_SMART
        NepalBankParser(),  // Nepal Bank Limited (Nepal) — NBL_Alert
        SiddharthaBankParser(),  // Siddhartha Bank Limited (Nepal)
        PrimeCommercialBankParser(),  // Prime Commercial Bank (Nepal)
        MPesaMozambiqueParser(),  // M-Pesa Mozambique (must be before Tanzania & Kenya; gates on Portuguese "Confirmado" + "MT")
        MPesaTanzaniaParser(),  // M-Pesa Tanzania (must be before Kenya M-PESA)
        MPESAParser(),  // M-PESA (Kenya)
        SelcomPesaParser(),  // Selcom Pesa (Tanzania)
        CrdbBankParser(),  // CRDB Bank (Tanzania) — bilingual Swahili/English, multi-currency cards
        MixxByYasParser(),  // Mixx by Yas (Tanzania) — must precede TigoPesaParser (shares MIXXBYYAS sender; claims newer Mixx-specific formats)
        TigoPesaParser(),  // Tigo Pesa / Mixx by Yas (Tanzania)
        DiamondTrustBankParser(),  // Diamond Trust Bank (DTB) Tanzania
        EquityBankKenyaParser(),  // Equity Bank (Kenya) (#894)
        CIBEgyptParser(),  // CIB - Commercial International Bank (Egypt)
        ArabBankParser(),  // Arab Bank (Egypt) — multi-currency card, English + Arabic SMS
        NationalBankOfEgyptParser(),  // National Bank of Egypt / NBE (Egypt) — Arabic SMS (#762)
        BanqueMisrParser(),  // Banque Misr (Egypt) — sender "Banque Misr", Arabic account + English/Arabic card SMS
        CreditAgricoleEgyptParser(),  // Credit Agricole Egypt (Egypt) — sender "CA-Egypt", Arabic card/account + English InstaPay SMS
        HousingAndDevelopmentBankParser(),  // Housing & Development Bank / HDB (Egypt) — sender "HDB t 19995" only; a bare "HDB" is an Indian lender
        EgyptPostParser(),  // Egypt Post (Egypt) — sender "EGYPT POST", Arabic card purchase SMS
        JordanIslamicBankParser(),  // Jordan Islamic Bank (Jordan) — JIB, Arabic SMS
        IslamicInternationalArabBankParser(),  // Islamic International Arab Bank (Jordan) — ARABIISLAMI
        BankAlEtihadParser(),  // Bank al Etihad (Jordan) — BankEtihad
        SafwaIslamicBankParser(),  // Safwa Islamic Bank (Jordan)
        OrangeMoneyJordanParser(),  // Orange Money (Jordan) — OrangeMoney wallet
        DhanlaxmiBankParser(),  // Dhanlaxmi Bank (India)
        DOPBankParser(),  // Department of Post (India)
        HuntingtonBankParser(),  // Huntington Bank (USA)
        StandardCharteredBangladeshParser(),  // StanChartBD, must precede shared-brand parsers
        StandardCharteredNigeriaParser(),  // Standard Chartered Bank Nigeria - must precede the India/Pakistan parser (shared sender)
        StandardCharteredBankParser(),  // Standard Chartered Bank (India and Pakistan)
        EquitasBankParser(),  // Equitas Small Finance Bank (India)
        TelebirrParser(),  // Telebirr (Ethiopia)
        ZemenBankParser(),  // Zemen Bank (Ethiopia)
        DashenBankParser(),  // Dashen Bank (Ethiopia)
        BankOfAbyssiniaParser(),  // Bank of Abyssinia (Ethiopia)
        ZamZamBankParser(),  // ZamZam Bank (Ethiopia)
        SiketBankParser(),  // Siket Bank (Ethiopia)
        AwashBankParser(),  // Awash Bank (Ethiopia)
        ApolloParser(),  // Apollo mobile wallet (Ethiopia)
        FaysalBankParser(),  // Faysal Bank (Pakistan)
        MelliBankParser(),  // Melli Bank (Iran)
        MellatBankParser(), // Mellat Bank (Iran)
        PasargadBankParser(), // Pasargad Bank (Iran)
        ParsianBankParser(),  // Parsian Bank (Iran)
        BankinoBankParser(),  // Bankino / Middle East Bank (Iran)
        BluBankParser(),  // blu Bank (Iran)
        RefahBankParser(),  // Refah Bank (Iran)
        BangkokBankParser(),  // Bangkok Bank (Thailand)
        KasikornBankParser(),  // Kasikorn Bank (Thailand)
        SiamCommercialBankParser(),  // Siam Commercial Bank (Thailand)
        KrungThaiBankParser(),  // Krungthai Bank (Thailand)
        KrungsriBankParser(),  // Krungsri / Bank of Ayudhya (Thailand)
        TTBBankParser(),  // TMBThanachart Bank (Thailand)
        GSBBankParser(),  // Government Savings Bank (Thailand)
        BAACBankParser(),  // BAAC (Thailand)
        UOBThailandParser(),  // UOB Thailand
        CIMBThaiParser(),  // CIMB Thai (Thailand)
        KTCCreditCardParser(),  // KTC Credit Card (Thailand)
        TBankParser(),  // T-Bank / Tinkoff (Russia)
        DubaiFirstParser(),  // Dubai First (UAE credit cards, app notifications)
        ChaseUKParser(),  // Chase UK (GBP, app notifications) — before the US Chase parser
        ChaseBankParser(),  // Chase Bank (USA)
        Trading212Parser(),  // Trading 212 (app notifications)
        AlRajhiBankParser(),  // Al Rajhi Bank (Saudi Arabia)
        BSFBankParser(),  // Banque Saudi Fransi / BSF (Saudi Arabia)
        SNBAlAhliBankParser(),  // Saudi National Bank / Al Ahli Bank (Saudi Arabia)
        STCBankParser(),  // STC Bank (Saudi Arabia)
        SabbBankParser(),  // SABB - Saudi Awwal Bank (Saudi Arabia)
        MobilyPayParser(),  // Mobily Pay (Saudi Arabia)
        BarqParser(),  // Barq (Saudi Arabia)
        D360BankParser(),  // D360 Bank (Saudi Arabia)
        MBankCZParser(),  // mBank CZ (Czech Republic)
        SparkasseRheinMaasParser(),  // Sparkasse Rhein-Maas (Germany)
        EnparaBankParser(),  // Enpara (Turkey) — push notifications
        BankMuscatParser(),  // Bank Muscat (Oman)
        GreaterBankParser(),  // Greater Bank (India)
        BPCEParser(),  // BPCE (France)
        FinecoBankParser(),  // Fineco (Italy)
        SampathBankParser(),  // Sampath Bank (Sri Lanka)
        NationsTrustBankParser(),  // Nations Trust Bank (Sri Lanka)
        NationalSavingsBankParser(),  // National Savings Bank / NSB (Sri Lanka)
        NDBBankParser(),  // National Development Bank / NDB (Sri Lanka)
        HNBBankParser(),  // Hatton National Bank / HNB (Sri Lanka); exact "HNB" sender, no overlap with the others
        ComBankParser(),  // Commercial Bank of Ceylon / ComBank (Sri Lanka) (#848)
        BOCBankParser(),  // Bank of Ceylon / BOC (Sri Lanka)
        CityBankBangladeshParser(),
        IFICBangladeshParser(),  // IFIC Bank (Bangladesh) // City Bank PLC (Bangladesh)
        BRACBankParser(),  // BRAC Bank (Bangladesh) (#943)
        BkashParser(),  // bKash (Bangladesh) — mobile money
        AccessBankParser(),  // Access Bank (Nigeria)
        ZenithBankParser(),  // Zenith Bank (Nigeria)
        KeystoneBankParser(),  // Keystone Bank (Nigeria)
        JaizBankParser(),  // Jaiz Bank (Nigeria)
        OpayBankParser(),  // Opay (Nigeria)
        MoniepointParser(),  // Moniepoint MFB (Nigeria)
        GTBankParser(),  // Guaranty Trust Bank / GTBank (Nigeria)
        VFDBankParser()  // VFD Microfinance Bank (Nigeria)
        // Add more bank parsers here as we implement them
    )

    /**
     * Returns the appropriate bank parser for the given sender.
     * Returns null if no specific parser is found.
     */
    fun getParser(sender: String): BankParser? {
        return parsers.firstOrNull { it.canHandle(sender) }
    }

    /**
     * Returns every parser whose canHandle matches the sender.
     * Multiple parsers can share a sender (e.g. M-Pesa Kenya/Tanzania/Mozambique);
     * content-aware dispatch in [parse] picks the right one.
     */
    fun getParsers(sender: String): List<BankParser> = parsers.filter { it.canHandle(sender) }

    /**
     * Content-aware dispatch: tries every canHandle-matching parser and returns the
     * first non-null parse(). This un-shadows parsers that share a sender ID — each
     * parser gates its own parse() by message content and returns null otherwise.
     */
    fun parse(smsBody: String, sender: String, timestamp: Long): ParsedTransaction? =
        getParsers(sender).firstNotNullOfOrNull { it.parse(smsBody, sender, timestamp) }

    /**
     * Returns the bank parser for the given bank name.
     * Returns null if no specific parser is found.
     */
    fun getParserByName(bankName: String): BankParser? {
        return parsers.firstOrNull { it.getBankName() == bankName }
    }

    /**
     * Returns all available bank parsers.
     */
    fun getAllParsers(): List<BankParser> = parsers
}
