package com.example.ui

import com.example.ui.SharedComponents.commonHead
import com.example.ui.SharedComponents.commonStyles
import com.example.ui.SharedComponents.siteFooter
import com.example.ui.SharedComponents.siteHeader
import io.ktor.server.application.*
import io.ktor.server.html.*
import kotlinx.html.*

/**
 * Origin-story page mirroring the app's "Who made this?" screen.
 */
object WhyViews {

    private data class Chapter(
        val title: String,
        val badge: String,
        val body: String,
        val accent: String,
    )

    private val chapters: List<Chapter>
        get() = listOf(
            Chapter(
                title = "What was missing",
                badge = "Chapter 1",
                body = "I used a closed-source SMS expense tracker for years because it parsed messages well, caught duplicates, linked refunds, and had a good interface. But it was closed source and had no Beancount support, no automatic rules, and no lock for sensitive numbers. Other real-life situations where a person gives me some money in advance for a future payment also couldn't be properly linked in the app. Apps on GitHub had some of those features, but never all of them together.",
                accent = "#F87171",
            ),
            Chapter(
                title = "Finding ${BrandConfig.UPSTREAM_NAME}",
                badge = "Chapter 2",
                body = "Then I found ${BrandConfig.UPSTREAM_NAME}! It already covered most of what I liked about the closed-source app, including SMS parsing, budgets, subscriptions, loans, and a solid UI. Best of all, it was open source! ${BrandConfig.APP_NAME} exists because of that base.",
                accent = "#34D399",
            ),
            Chapter(
                title = "Why the name ${BrandConfig.APP_NAME}?",
                badge = "Chapter 3",
                body = "The name comes from automating as much as I could around money. That now includes reading bank emails too, since some banks only send SMS for larger amounts while email alerts stay free. On top of ${BrandConfig.UPSTREAM_NAME}, I've added Beancount import/export, sensitive data locks, a custom PIN, Shake Lock, refund links, duplicate clusters, Freeze Periods, Financial Brain, scheduled backups, and maybe more!",
                accent = "#38BDF8",
            ),
            Chapter(
                title = "Built with AI",
                badge = "Chapter 4",
                body = "I am a computer engineer who built Android apps long before Kotlin existed. I am still learning Kotlin, and I built ${BrandConfig.APP_NAME} with heavy help from AI. It is free, Android-only, and has no Pro version. Because this fork has drifted far from upstream, fixes and upstream merges may not always happen at the same pace. AI tokens cost money, and if this app helped you, do consider donating. Starts from as low as 1 rupee!",
                accent = "#FBBF24",
            ),
        )

    suspend fun ApplicationCall.respondWhyPage() {
        respondHtml {
            lang = "en"
            head {
                commonHead(
                    pageTitle = "Why ${BrandConfig.APP_NAME}? — The story behind the app",
                    description = "The story behind ${BrandConfig.APP_NAME}: why it was built on top of ${BrandConfig.UPSTREAM_NAME}, how it was made, and what makes it different.",
                    canonicalPath = "/why-autocent",
                )
                style { unsafe { +commonStyles; +whyStyles } }
            }
            body {
                siteHeader(currentPage = "why")
                main(classes = "why-wrap") {
                    section(classes = "why-hero") {
                        span(classes = "why-kicker") { +"Who made this?" }
                        h1 { +"The story behind ${BrandConfig.APP_NAME}" }
                        p(classes = "why-lede") {
                            +"An honest look at why this fork exists, what ${BrandConfig.UPSTREAM_NAME} already gave it, and how it was built."
                        }
                        div(classes = "why-hero-actions") {
                            a(href = "${BrandConfig.REPO_URL}/releases", target = "_blank", classes = "btn btn-primary") {
                                attributes["rel"] = "noopener noreferrer"
                                +"Download ${BrandConfig.APP_NAME}"
                            }
                            a(href = "/", classes = "btn btn-secondary") {
                                +"Explore the guide"
                            }
                            a(href = BrandConfig.UPSTREAM_URL, target = "_blank", classes = "btn btn-secondary") {
                                attributes["rel"] = "noopener noreferrer"
                                +"Visit ${BrandConfig.UPSTREAM_NAME}"
                            }
                        }
                    }

                    section(classes = "why-grid") {
                        chapters.forEach { ch ->
                            article(classes = "why-card") {
                                attributes["style"] = "--ch-accent: ${ch.accent}"
                                div(classes = "why-card-top") {
                                    span(classes = "why-dot") {}
                                    span(classes = "why-badge") { +ch.badge }
                                }
                                h2 { +ch.title }
                                p { +ch.body }
                            }
                        }
                    }

                    section(classes = "why-bottom") {
                        div {
                            h2 { +"Open source, Android-only, completely free" }
                            p {
                                +"No ads, no Pro tier, and no hidden servers. Inspect the code, grab the latest APK from GitHub Releases, or contribute an email parser for your bank."
                            }
                        }
                        div(classes = "why-bottom-actions") {
                            a(href = BrandConfig.REPO_URL, target = "_blank", classes = "btn btn-secondary") {
                                attributes["rel"] = "noopener noreferrer"
                                +"View source on GitHub"
                            }
                            a(href = "${BrandConfig.REPO_URL}/releases", target = "_blank", classes = "btn btn-primary") {
                                attributes["rel"] = "noopener noreferrer"
                                +"GitHub Releases"
                            }
                        }
                    }
                }
                siteFooter()
            }
        }
    }

    private val whyStyles = """
        .why-wrap { max-width: 1120px; margin: 0 auto; padding: 12px 24px 80px; }
        .why-hero {
          padding: 48px 44px; margin: 8px 0 34px; border-radius: 28px;
          background:
            radial-gradient(640px 360px at 10% 0%, rgba(16, 185, 129, 0.22), transparent 65%),
            radial-gradient(500px 320px at 95% 100%, rgba(56, 189, 248, 0.14), transparent 65%),
            var(--surface);
          border: 1px solid var(--line);
          box-shadow: 0 28px 64px -32px rgba(0,0,0,.85), inset 0 1px 0 rgba(255,255,255,.08);
        }
        .why-kicker {
          display: inline-block; font-family: var(--mono); font-size: 13px; letter-spacing: .09em;
          text-transform: uppercase; color: var(--blue);
          background: rgba(52,211,153,.12); border: 1px solid var(--line);
          padding: 5px 14px; border-radius: 999px; margin-bottom: 18px;
        }
        .why-hero h1 {
          font-size: clamp(38px, 5vw, 58px); line-height: 1.04; letter-spacing: -.04em;
          font-weight: 800; margin: 0 0 16px;
          background: linear-gradient(135deg, #ECFDF5 30%, #6EE7B7 76%, #2DD4BF 100%);
          -webkit-background-clip: text; -webkit-text-fill-color: transparent; background-clip: text;
        }
        .why-lede { font-size: 20px; line-height: 1.58; color: #BFD2CB; margin: 0 0 28px; max-width: 56ch; }
        .why-hero-actions { display: flex; flex-wrap: wrap; gap: 12px; }
        .why-hero-actions .btn { font-size: 15.5px; padding: 13px 24px; }

        .why-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 20px; }
        .why-card {
          position: relative; padding: 32px 32px 34px; border-radius: 24px;
          background: var(--surface); border: 1px solid var(--line-soft);
          box-shadow: inset 0 1px 0 rgba(255,255,255,.05);
          transition: border-color .2s, transform .2s, box-shadow .2s;
          overflow: hidden;
        }
        .why-card::before {
          content: ""; position: absolute; top: 0; left: 0; right: 0; height: 3px;
          background: var(--ch-accent, var(--blue)); opacity: .85;
        }
        .why-card:hover {
          border-color: var(--line); transform: translateY(-3px);
          box-shadow: 0 22px 48px -28px rgba(0,0,0,.85);
        }
        .why-card-top { display: flex; align-items: center; gap: 10px; margin-bottom: 16px; }
        .why-dot { width: 10px; height: 10px; border-radius: 50%; background: var(--ch-accent, var(--blue)); box-shadow: 0 0 14px var(--ch-accent, var(--blue)); }
        .why-badge { font-family: var(--mono); font-size: 12.5px; letter-spacing: .08em; text-transform: uppercase; color: var(--muted); }
        .why-card h2 { font-size: 26px; font-weight: 800; letter-spacing: -.025em; margin: 0 0 14px; color: var(--text); }
        .why-card p { font-size: 17.5px; line-height: 1.72; color: #C2D4CE; margin: 0; }

        .why-bottom {
          margin-top: 28px; padding: 32px 36px; border-radius: 24px;
          background: linear-gradient(120deg, rgba(16,185,129,.14), rgba(45,212,191,.06));
          border: 1px solid var(--line);
          display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 20px;
        }
        .why-bottom h2 { font-size: 24px; font-weight: 800; margin: 0 0 6px; }
        .why-bottom p { font-size: 16.5px; color: #BFD2CB; margin: 0; max-width: 54ch; line-height: 1.6; }
        .why-bottom-actions { display: flex; flex-wrap: wrap; gap: 10px; }
        .why-bottom-actions .btn { font-size: 15px; padding: 11px 22px; }

        @media (max-width: 820px) {
          .why-wrap { padding: 8px 16px 56px; }
          .why-hero { padding: 28px 22px; border-radius: 22px; }
          .why-grid { grid-template-columns: minmax(0, 1fr); }
          .why-card { padding: 24px 22px; }
          .why-card h2 { font-size: 22px; }
          .why-card p { font-size: 16.5px; }
          .why-bottom { padding: 24px 20px; }
        }
    """
}
