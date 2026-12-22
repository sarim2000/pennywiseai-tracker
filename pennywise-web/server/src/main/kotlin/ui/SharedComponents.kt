package com.example.ui

import kotlinx.html.*

object SharedComponents {

    /** Absolute origin — needed for canonical/OG tags and the sitemap. */
    val SITE_ORIGIN: String get() = BrandConfig.SITE_ORIGIN

    val PLAY_STORE_URL: String get() = BrandConfig.PLAY_STORE_URL

    /**
     * @param description meta description — the snippet Google shows under the result.
     *   Keep it under ~160 chars and make it answer the query the page targets.
     * @param canonicalPath absolute path (e.g. "/banks/hdfc-bank") for the canonical URL.
     * @param htmx load htmx from the CDN. Off by default: only the parser and feedback
     *   pages actually use it, and the landing pages shouldn't disclose a visitor's IP,
     *   User-Agent and Referer to a third party — nor block rendering on it — for a
     *   script they never call.
     */
    fun HEAD.commonHead(
        pageTitle: String,
        description: String? = null,
        canonicalPath: String? = null,
        htmx: Boolean = false,
    ) {
        title { +pageTitle }
        meta { charset = "utf-8" }
        meta { name = "viewport"; content = "width=device-width, initial-scale=1" }
        if (description != null) {
            meta { name = "description"; content = description }
        }
        if (canonicalPath != null) {
            link { rel = "canonical"; href = SITE_ORIGIN + canonicalPath }
            meta { attributes["property"] = "og:url"; content = SITE_ORIGIN + canonicalPath }
        }
        meta { attributes["property"] = "og:title"; content = pageTitle }
        if (description != null) {
            meta { attributes["property"] = "og:description"; content = description }
        }
        meta { attributes["property"] = "og:type"; content = "website" }
        meta { attributes["property"] = "og:image"; content = "$SITE_ORIGIN/static/logo.png" }
        meta { name = "twitter:card"; content = "summary" }
        meta { name = "theme-color"; content = "#070D0B" }
        link { rel = "icon"; href = "/static/logo.png" }
        // Archivo carries the headings; IBM Plex Mono renders the SMS and the parsed
        // fields, which is where most of this design's personality lives. Body text stays
        // on the system stack deliberately — it costs nothing on a mobile connection and
        // falls back correctly across the scripts this audience actually reads in.
        //
        // Self-hosted, NOT loaded from Google Fonts. This is the marketing site for an app
        // whose entire claim is that nothing leaves your device; shipping a third-party
        // font request would disclose every visitor's IP, User-Agent and Referer to Google
        // before the page rendered. See static/fonts/LICENSE.md. It also removes a
        // render-blocking cross-origin round trip. Preload only the face used above the
        // fold (the h1) — the rest load normally.
        link {
            rel = "preload"; href = "/static/fonts/archivo-variable-latin.woff2"
            attributes["as"] = "font"
            attributes["type"] = "font/woff2"
            attributes["crossorigin"] = ""
        }
        if (htmx) script { src = "https://unpkg.com/htmx.org@1.9.12" }
    }

    fun FlowContent.siteHeader(currentPage: String = "") {
        div(classes = "header") {
            div(classes = "header-content") {
                div(classes = "logo-section") {
                    a(href = "/") {
                        img(src = "/static/logo.png", alt = BrandConfig.APP_DISPLAY_NAME, classes = "logo")
                        span(classes = "logo-text") { +BrandConfig.APP_DISPLAY_NAME }
                    }
                }
                nav(classes = "nav-links") {
                    a(href = "/guide", classes = if (currentPage == "guide") "active" else "") {
                        +"Guide"
                    }
                    a(href = "/tools/parse", classes = if (currentPage == "parse") "active" else "") {
                        +"Parser"
                    }
                    a(href = "/banks", classes = if (currentPage == "banks") "active" else "") {
                        +"Supported banks"
                    }
                    a(href = "/why-autocent", classes = if (currentPage == "why") "active" else "") {
                        +"Why ${BrandConfig.APP_NAME}?"
                    }
                    a(
                        href = "${BrandConfig.REPO_URL}/releases",
                        target = "_blank",
                        classes = "nav-download"
                    ) {
                        attributes["rel"] = "noopener noreferrer"
                        +"Download"
                    }
                    a(href = BrandConfig.REPO_URL, target = "_blank", classes = "") {
                        attributes["aria-label"] = "GitHub"
                        unsafe {
                            +"""<svg fill="currentColor" viewBox="0 0 24 24" width="20" height="20"><path d="M12 2C6.477 2 2 6.484 2 12.017c0 4.425 2.865 8.18 6.839 9.504.5.092.682-.217.682-.483 0-.237-.008-.868-.013-1.703-2.782.605-3.369-1.343-3.369-1.343-.454-1.158-1.11-1.466-1.11-1.466-.908-.62.069-.608.069-.608 1.003.07 1.531 1.032 1.531 1.032.892 1.53 2.341 1.088 2.91.832.092-.647.35-1.088.636-1.338-2.22-.253-4.555-1.113-4.555-4.951 0-1.093.39-1.988 1.029-2.688-.103-.253-.446-1.272.098-2.65 0 0 .84-.27 2.75 1.026A9.564 9.564 0 0112 6.844c.85.004 1.705.115 2.504.337 1.909-1.296 2.747-1.027 2.747-1.027.546 1.379.202 2.398.1 2.651.64.7 1.028 1.595 1.028 2.688 0 3.848-2.339 4.695-4.566 4.943.359.309.678.92.678 1.855 0 1.338-.012 2.419-.012 2.747 0 .268.18.58.688.482A10.019 10.019 0 0022 12.017C22 6.484 17.522 2 12 2z"/></svg>"""
                        }
                    }
                }
            }
        }
    }

    fun FlowContent.siteLegal() {
        div(classes = "site-legal") {
            p(classes = "site-legal-links") {
                a(href = "/terms") { +"Terms" }
                +" · "
                a(href = "/privacy") { +"Privacy Policy" }
            }
            p(classes = "site-legal-copy") {
                +"Copyright © 2026 "
                a(href = "https://github.com/paresh996", target = "_blank") {
                    attributes["rel"] = "noopener noreferrer"
                    +"Paresh Kalinani"
                }
                +"."
            }
            p(classes = "site-legal-copy") {
                +"Licensed under the "
                a(href = "https://www.gnu.org/licenses/agpl-3.0.en.html", target = "_blank") {
                    attributes["rel"] = "noopener noreferrer"
                    +"GNU AGPLv3"
                }
                +"."
            }
        }
    }

    /**
     * Attribution footer shown on every web page, crediting the upstream PennyWise base.
     */
    fun FlowContent.siteFooter() {
        footer(classes = "site-credit") {
            div(classes = "site-credit-inner") {
                p(classes = "site-credit-note") { +BrandConfig.ATTRIBUTION_NOTE }
                a(
                    href = BrandConfig.UPSTREAM_URL,
                    target = "_blank",
                    classes = "btn btn-secondary site-credit-btn"
                ) {
                    attributes["rel"] = "noopener noreferrer"
                    +BrandConfig.ATTRIBUTION_CTA
                }
            }
            siteLegal()
        }
    }

    val commonStyles = """
        /* Self-hosted — see static/fonts/LICENSE.md for why and under what licence. */
        @font-face {
          font-family: 'Archivo';
          src: url('/static/fonts/archivo-variable-latin.woff2') format('woff2-variations');
          font-weight: 600 800;
          font-style: normal;
          font-display: swap;
        }
        @font-face {
          font-family: 'IBM Plex Mono';
          src: url('/static/fonts/ibm-plex-mono-400-latin.woff2') format('woff2');
          font-weight: 400;
          font-style: normal;
          font-display: swap;
        }
        @font-face {
          font-family: 'IBM Plex Mono';
          src: url('/static/fonts/ibm-plex-mono-500-latin.woff2') format('woff2');
          font-weight: 500;
          font-style: normal;
          font-display: swap;
        }
        :root {
          color-scheme: dark;
          /* Autocent visual identity: deep obsidian-teal canvas, frosted surfaces,
             emerald primary accent, paired with crisp semantic money colors. */
          --ink: #070D0B;
          --surface: rgba(16, 26, 23, 0.86);
          --surface-2: #14221F;
          --surface-solid: #101A17;
          --line: rgba(110, 231, 183, 0.16);
          --line-soft: rgba(255, 255, 255, 0.08);
          --text: #ECFDF5;
          --muted: #93A8A1;
          --blue: #34D399;
          --amber: #FBBF24;
          --mint: #2DD4BF;
          --violet: #38BDF8;
          --accent-glow: rgba(52, 211, 153, 0.16);
          --display: 'Archivo', -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif;
          --body: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, Oxygen, Ubuntu, Cantarell, 'Helvetica Neue', Arial, sans-serif;
          --mono: 'IBM Plex Mono', ui-monospace, SFMono-Regular, Menlo, monospace;
        }
        * { box-sizing: border-box; }
        body {
          background-color: var(--ink);
          background-image:
            radial-gradient(900px 520px at 12% -6%, rgba(16, 185, 129, 0.18), transparent 60%),
            radial-gradient(760px 460px at 92% 4%, rgba(56, 189, 248, 0.12), transparent 58%),
            radial-gradient(640px 480px at 50% 100%, rgba(45, 212, 191, 0.08), transparent 60%);
          background-attachment: fixed;
          color: var(--text);
          font-family: var(--body);
          margin: 0;
          font-size: 16.5px;
          line-height: 1.62;
          -webkit-font-smoothing: antialiased;
        }
        ::selection { background: rgba(52,211,153,.28); }
        a:focus-visible, button:focus-visible, summary:focus-visible { outline: 2px solid var(--blue); outline-offset: 3px; border-radius: 6px; }
        .header { background: transparent; padding: 14px 20px 0; margin-bottom: 24px; position: sticky; top: 0; z-index: 50; }
        .header-content {
          max-width: 1280px; margin: 0 auto; padding: 12px 22px;
          display: flex; align-items: center; justify-content: space-between;
          background: rgba(9, 17, 15, 0.84);
          backdrop-filter: saturate(160%) blur(18px);
          -webkit-backdrop-filter: saturate(160%) blur(18px);
          border: 1px solid var(--line-soft);
          border-radius: 20px;
          box-shadow: 0 14px 36px -20px rgba(0, 0, 0, 0.88), inset 0 1px 0 rgba(255, 255, 255, 0.06);
        }
        .logo-section { display: flex; align-items: center; gap: 12px; }
        .logo-section a { display: flex; align-items: center; gap: 12px; text-decoration: none; color: inherit; }
        .logo { width: 34px; height: 34px; border-radius: 10px; box-shadow: 0 0 0 1px rgba(52,211,153,.3); }
        .logo-text { font-family: var(--display); font-size: 19px; font-weight: 800; letter-spacing: -.025em; }
        .nav-links { display: flex; gap: 8px; align-items: center; }
        .nav-links a { color: var(--muted); text-decoration: none; display: flex; align-items: center; gap: 6px; padding: 8px 16px; border-radius: 999px; transition: color .18s, background .18s; font-size: 15.5px; font-weight: 600; }
        .nav-links a:hover { color: var(--text); background: rgba(255, 255, 255, 0.06); }
        .nav-links a.active { color: #052E16; background: var(--blue); font-weight: 700; }
        .nav-links a.nav-download { color: #052E16; background: var(--blue); font-weight: 700; margin-left: 4px; }
        .nav-links a.nav-download:hover { background: #6EE7B7; color: #052E16; box-shadow: 0 8px 22px -10px rgba(52,211,153,.55); }
        .nav-links svg { width: 20px; height: 20px; }
        .container { max-width: 1240px; margin: 0 auto; padding: 28px; }
        h1, h2, h3 { font-family: var(--display); letter-spacing: -.025em; }
        h1 { margin: 0 0 8px 0; font-size: 28px; font-weight: 800; }
        .muted { color: var(--muted); font-size: 15.5px; }
        label { display: block; font-weight: 600; margin: 12px 0 6px; color: var(--text); font-size: 14px; }
        input[type=text], input[type=email], textarea, select { width: 100%; padding: 12px 14px; background: var(--surface); border: 1px solid var(--line-soft); border-radius: 12px; font-size: 14px; color: var(--text); font-family: inherit; transition: border-color .15s, box-shadow .15s; }
        input[type=text]::placeholder, textarea::placeholder { color: var(--muted); }
        input[type=text]:focus, textarea:focus, select:focus { outline: none; border-color: var(--blue); box-shadow: 0 0 0 3px var(--accent-glow); }
        textarea { min-height: 100px; resize: vertical; font-family: var(--mono); font-size: 13px; }
        button { padding: 10px 18px; background: var(--blue); color: #052E16; border: 1px solid var(--blue); border-radius: 12px; cursor: pointer; font-weight: 700; font-size: 14px; font-family: inherit; transition: transform .12s, background .15s, color .15s, box-shadow .15s; }
        button:hover { background: #6EE7B7; border-color: #6EE7B7; box-shadow: 0 8px 24px -10px rgba(52,211,153,.55); }
        button:disabled { opacity: .6; cursor: not-allowed; }
        .card { background: var(--surface); border: 1px solid var(--line-soft); border-radius: 18px; padding: 20px; margin-top: 16px; box-shadow: inset 0 1px 0 rgba(255,255,255,.04); }
        .spinner { display: none; width: 16px; height: 16px; border: 2px solid var(--line); border-top-color: #052E16; border-radius: 50%; animation: spin 1s linear infinite; margin-left: 8px; vertical-align: middle; }
        .htmx-request .spinner { display: inline-block; }
        @keyframes spin { to { transform: rotate(360deg) } }
        /* --- content pages (supported banks / country landing) --- */
        .breadcrumb { font-family: var(--mono); font-size: 12px; color: var(--muted); margin-bottom: 22px; letter-spacing: .01em; }
        .breadcrumb a { color: var(--muted); text-decoration: none; }
        .breadcrumb a:hover { color: var(--blue); }
        .prose { max-width: 720px; margin: 0 auto; }
        .prose h1 { font-size: clamp(32px, 5vw, 46px); font-weight: 800; line-height: 1.06; margin: 0 0 16px; background: linear-gradient(135deg, #ECFDF5 30%, #6EE7B7 100%); -webkit-background-clip: text; -webkit-text-fill-color: transparent; background-clip: text; }
        .prose h2 { font-size: 21px; font-weight: 700; margin: 52px 0 12px; }
        .prose h3 { font-size: 16px; margin: 22px 0 6px; }
        .prose p { color: #C2D4CE; margin: 12px 0; }
        .prose ul, .prose ol { color: #C2D4CE; padding-left: 20px; }
        .prose li { margin: 8px 0; }
        .prose a { color: var(--blue); text-underline-offset: 3px; }
        .lede { font-size: 18px; line-height: 1.6; color: var(--muted) !important; max-width: 36em; }
        .eyebrow { font-family: var(--mono); font-size: 11px; font-weight: 500; letter-spacing: .12em; text-transform: uppercase; color: var(--blue); }
        .cta-row { display: flex; gap: 10px; flex-wrap: wrap; margin: 26px 0; }
        .btn { display: inline-block; padding: 12px 22px; border-radius: 999px; text-decoration: none; font-weight: 700; font-size: 14px; transition: transform .15s, background .15s, color .15s, border-color .15s, box-shadow .15s; }
        a.btn-primary { background: var(--blue); color: #052E16; border: 1px solid var(--blue); }
        a.btn-primary:hover { background: #6EE7B7; border-color: #6EE7B7; color: #052E16; transform: translateY(-1px); box-shadow: 0 10px 26px -10px rgba(52,211,153,.6); }
        a.btn-secondary { background: rgba(255,255,255,0.03); color: var(--text); border: 1px solid var(--line); }
        a.btn-secondary:hover { border-color: var(--blue); background: rgba(52,211,153,.08); }
        a.btn:active { transform: translateY(1px); }
        .grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(200px, 1fr)); gap: 10px; margin: 18px 0; }
        .grid a { display: block; padding: 12px 15px; background: var(--surface); border: 1px solid var(--line-soft); border-radius: 13px; color: #D1E3DD; text-decoration: none; font-size: 14px; transition: border-color .18s, color .18s, background .18s, transform .18s; }
        .grid a:hover { border-color: var(--line); color: var(--text); background: var(--surface-2); transform: translateY(-2px); }
        .country-head { display: flex; align-items: center; gap: 10px; margin: 44px 0 4px; flex-wrap: wrap; }
        .country-head h2 { margin: 0; }
        .country-head h2 a { color: var(--text); text-decoration: none; }
        .country-head h2 a:hover { color: var(--blue); }
        .pill { display: inline-block; padding: 3px 11px; border-radius: 999px; background: rgba(52,211,153,.08); border: 1px solid var(--line); color: var(--blue); font-family: var(--mono); font-size: 11px; }
        .faq details { border-bottom: 1px solid var(--line-soft); padding: 15px 0; margin: 0; }
        .faq details summary { color: var(--text); font-weight: 600; font-size: 15px; cursor: pointer; list-style: none; display: flex; gap: 10px; align-items: baseline; }
        .faq details summary::-webkit-details-marker { display: none; }
        .faq details summary::before { content: "+"; color: var(--blue); font-family: var(--mono); font-weight: 600; }
        .faq details[open] summary::before { content: "−"; }
        .faq details p { margin: 10px 0 2px 20px; }
        .path { font-family: var(--mono); font-size: 13px; color: #A7F3D0; background: rgba(52,211,153,.08); border: 1px solid var(--line); border-radius: 7px; padding: 2px 8px; }
        .footnote { margin-top: 56px; padding-top: 22px; border-top: 1px solid var(--line-soft); color: var(--muted); font-size: 13px; }
        .footnote a { color: var(--blue); }
        .site-credit { margin: 24px auto 40px; max-width: 1280px; padding: 0 24px; }
        .site-credit-inner {
          display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 16px;
          padding: 22px 26px; border-radius: 20px;
          background: var(--surface); border: 1px solid var(--line-soft);
        }
        .site-credit-note { margin: 0; color: var(--muted); font-size: 15px; }
        a.site-credit-btn { padding: 10px 20px; font-size: 14.5px; }
        .site-legal { margin-top: 18px; text-align: center; color: var(--muted); font-size: 13.5px; }
        .site-legal p { margin: 6px 0; }
        .site-legal a { color: var(--blue); text-decoration: none; }
        .site-legal a:hover { text-decoration: underline; }

        /* ---------------------------------------------------------------------
           The parse strip — this page's signature.
           A real, already-anonymised message from this bank sits on top with the
           exact substrings the parser consumed tinted in place; the fields it
           produced sit underneath in the same colours. The colour IS the mapping,
           which is why nothing here is decorative.
           --------------------------------------------------------------------- */
        .parse { margin: 30px 0 8px; }
        .parse .eyebrow { display: block; margin-bottom: 10px; }
        .sms { background: var(--surface); border: 1px solid var(--line); border-radius: 14px 14px 14px 4px; padding: 16px 18px; }
        .sms-from { display: flex; align-items: center; gap: 8px; font-family: var(--mono); font-size: 11px; color: var(--muted); margin-bottom: 10px; }
        .sms-from b { color: var(--text); font-weight: 500; letter-spacing: .04em; }
        .sms-dot { width: 6px; height: 6px; border-radius: 50%; background: var(--mint); flex: none; }
        .sms-body { font-family: var(--mono); font-size: 13.5px; line-height: 1.75; color: #C9D3DE; word-break: break-word; }
        /* No horizontal padding: it would widen the highlighted run and visibly break the
           spacing of the surrounding sentence. The tint and underline carry the mapping. */
        .sms-body mark { background: transparent; padding: 0; font-weight: 500; }
        .f-amount   { color: var(--amber); box-shadow: inset 0 -1px 0 rgba(255,183,77,.45); }
        .f-merchant { color: var(--violet); box-shadow: inset 0 -1px 0 rgba(183,155,255,.45); }
        .f-account  { color: var(--violet); box-shadow: inset 0 -1px 0 rgba(56,189,248,.45); }
        .f-ref      { color: var(--mint); box-shadow: inset 0 -1px 0 rgba(45,212,191,.45); }
        .parse-arrow { display: flex; align-items: center; gap: 10px; margin: 0; padding: 12px 0 12px 22px; }
        .parse-arrow span { font-family: var(--mono); font-size: 11px; letter-spacing: .08em; text-transform: uppercase; color: var(--muted); }
        .parse-arrow i { display: block; width: 1px; height: 22px; background: linear-gradient(var(--line), var(--muted)); }
        .parsed { background: var(--surface-2); border: 1px solid var(--line); border-radius: 14px; padding: 16px 18px; }
        .parsed-top { display: flex; align-items: baseline; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
        .parsed-amount { font-family: var(--display); font-size: 30px; font-weight: 800; letter-spacing: -.03em; }
        .parsed-amount.out { color: var(--amber); }
        .parsed-amount.in { color: var(--mint); }
        .tag { font-family: var(--mono); font-size: 11px; letter-spacing: .06em; text-transform: uppercase; padding: 4px 9px; border-radius: 999px; border: 1px solid var(--line); color: var(--muted); }
        .fields { display: grid; grid-template-columns: repeat(auto-fit, minmax(140px, 1fr)); gap: 12px 18px; margin-top: 14px; padding-top: 14px; border-top: 1px solid var(--line-soft); }
        .field-k { font-family: var(--mono); font-size: 10.5px; letter-spacing: .1em; text-transform: uppercase; color: var(--muted); }
        .field-v { font-family: var(--mono); font-size: 13.5px; margin-top: 3px; word-break: break-word; }
        .parse-note { font-size: 12.5px; color: var(--muted); margin-top: 12px; }
        .parse-note a { color: var(--muted); }

        @media (max-width: 640px) {
          .header { position: static; margin-bottom: 22px; }
          .header-content { flex-direction: column; gap: 14px; }
          .container { padding: 18px 16px 32px; }
          h1 { font-size: 18px; }
          .logo-text { font-size: 16px; }
          .nav-links { width: 100%; justify-content: center; flex-wrap: wrap; gap: 16px; }
          .grid { grid-template-columns: 1fr 1fr; }
          .prose h2 { margin: 40px 0 10px; }
          .parsed-amount { font-size: 26px; }
          .sms-body { font-size: 12.5px; }
          .cta-row a.btn { flex: 1 1 100%; text-align: center; }
        }
        @media (prefers-reduced-motion: reduce) {
          * { animation-duration: .01ms !important; transition-duration: .01ms !important; }
        }
    """
}
