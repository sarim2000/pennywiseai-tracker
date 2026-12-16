package com.example.ui

import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.email.EmailParseResult
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import com.example.ui.BrandConfig
import com.example.ui.SharedComponents.commonHead
import com.example.ui.SharedComponents.commonStyles
import com.example.ui.SharedComponents.siteFooter
import com.example.ui.SharedComponents.siteHeader
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.html.*
import io.ktor.server.response.*
import kotlinx.html.*
import kotlinx.serialization.json.*
import kotlinx.serialization.encodeToString

object ParseViews {
    suspend fun ApplicationCall.respondParsePage() {
        respondHtml(HttpStatusCode.OK) {
            lang = "en"
            head {
                // Shares the site chrome rather than duplicating it — this page used to
                // carry its own copy of the header markup and ~50 lines of the same CSS,
                // which is why nav additions never reached the site's most-visited page.
                commonHead(
                    "Bank SMS parser — see what ${BrandConfig.APP_NAME} reads",
                    "Paste any bank SMS and see precisely which transaction details " +
                        "${BrandConfig.APP_NAME} extracts from it. Runs the same parser that ships in the app.",
                    "/tools/parse",
                    htmx = true,
                )
                style {
                    unsafe {
                        +commonStyles
                        +"""
                        .header-content, .container { max-width: 860px; }
                        .row { display: grid; grid-template-columns: 160px 1fr; gap: 8px; margin: 6px 0; }
                        .row > div:first-child { color: var(--muted); font-family: var(--mono); font-size: 12px; }
                        .row > div:last-child { word-break: break-word; font-family: var(--mono); font-size: 13.5px; }
                        details { margin-top: 12px; }
                        details summary { cursor: pointer; color: var(--muted); font-size: 14px; }
                        details pre { background: var(--ink); border: 1px solid var(--line); border-radius: 8px; padding: 12px; margin: 8px 0 0 0; overflow-x: auto; white-space: pre-wrap; word-wrap: break-word; font-size: 12px; font-family: var(--mono); }
                        .report-btn { margin-top: 12px; padding: 8px 14px; background: transparent; color: #FF8A8A; border: 1px solid rgba(255,138,138,.4); border-radius: 8px; cursor: pointer; font-size: 14px; }
                        .report-btn:hover { border-color: #FF8A8A; background: rgba(255,138,138,.08); }
                        .modal { display: none; position: fixed; top: 0; left: 0; width: 100%; height: 100%; background: rgba(0,0,0,0.8); z-index: 1000; align-items: center; justify-content: center; }
                        .modal.show { display: flex; }
                        .modal-content { background: var(--surface); border: 1px solid var(--line); border-radius: 14px; padding: 24px; width: 90%; max-width: 500px; max-height: 90vh; overflow-y: auto; }
                        .modal h3 { margin: 0 0 16px 0; }
                        .modal label { margin-top: 16px; }
                        .modal input[type=number] { width: 100%; padding: 12px; background: var(--surface); border: 1px solid var(--line); border-radius: 10px; color: var(--text); font-size: 14px; }
                        .modal select { width: 100%; padding: 12px; background: var(--surface); border: 1px solid var(--line); border-radius: 10px; color: var(--text); font-size: 14px; }
                        .modal-buttons { display: flex; gap: 12px; margin-top: 20px; }
                        .modal-buttons button { flex: 1; }
                        .success-msg { background: rgba(91,217,165,.1); border: 1px solid var(--mint); color: var(--mint); padding: 12px; border-radius: 10px; margin-top: 12px; }
                        .parsed-info { background: var(--surface-2); border: 1px solid var(--line); border-radius: 10px; padding: 16px; margin-bottom: 20px; }
                        .parsed-info h4 { margin: 0 0 12px 0; color: var(--muted); font-size: 14px; font-weight: 600; }
                        .parsed-info .info-row { display: flex; justify-content: space-between; padding: 6px 0; font-size: 14px; }
                        .parsed-info .info-label { color: var(--muted); }
                        .parsed-info .info-value { color: var(--text); font-weight: 500; }
                        .parsed-info .no-transaction { color: var(--muted); font-style: italic; }
                        .tabs { display: flex; gap: 8px; margin-bottom: 18px; }
                        .tab-btn { padding: 8px 16px; border-radius: 10px; border: 1px solid var(--line); background: var(--surface); color: var(--muted); cursor: pointer; font-weight: 600; font-size: 14px; }
                        .tab-btn.active { border-color: var(--mint); color: var(--mint); background: rgba(91,217,165,.08); }
                        .tab-panel { display: none; }
                        .tab-panel.active { display: block; }
                        .file-upload-row { display: flex; align-items: center; gap: 12px; margin-bottom: 14px; flex-wrap: wrap; }
                        .file-label { display: inline-flex; align-items: center; gap: 8px; padding: 9px 14px; border: 1px dashed var(--line); border-radius: 10px; cursor: pointer; font-size: 13px; color: var(--text); background: var(--surface-2); }
                        .file-status { color: var(--muted); font-size: 13px; font-family: var(--mono); }
                        .visually-hidden { position: absolute; width: 1px; height: 1px; overflow: hidden; clip: rect(0 0 0 0); white-space: nowrap; }
                        @media (max-width: 640px) {
                          .row { grid-template-columns: 1fr; }
                        }
                        """
                    }
                }
            }
            body {
                siteHeader(currentPage = "parse")

                div(classes = "container") {
                    h1 { +"SMS & Email Parser Tool" }
                    p(classes = "muted") { +"Test bank SMS and email parsing with instant feedback. Report issues to help improve accuracy." }

                    div(classes = "tabs") {
                        button(type = ButtonType.button, classes = "tab-btn active") {
                            id = "tab-sms"
                            attributes["onclick"] = "switchParseTab('sms')"
                            +"SMS"
                        }
                        button(type = ButtonType.button, classes = "tab-btn") {
                            id = "tab-email"
                            attributes["onclick"] = "switchParseTab('email')"
                            +"Email"
                        }
                    }

                    div(classes = "tab-panel active") {
                        id = "panel-sms"
                        form {
                            attributes["hx-post"] = "/htmx/parse"
                            attributes["hx-target"] = "#result"
                            attributes["hx-swap"] = "innerHTML"
                            attributes["hx-indicator"] = "#indicator"

                            label { htmlFor = "sender"; +"Sender ID" }
                            input(type = InputType.text, name = "sender") {
                                id = "sender"; placeholder = "e.g., VM-HDFC, AD-SBIBK-S"; required = true
                            }

                            label { htmlFor = "smsBody"; +"Message Body" }
                            textArea {
                                id = "smsBody"; name = "smsBody"; placeholder = "Paste SMS body here"; required = true
                            }

                            input(type = InputType.hidden, name = "timestamp") { id = "timestamp" }

                            button(type = ButtonType.submit) { +"Parse" }
                            span("spinner") { id = "indicator" }
                        }

                        div(classes = "card") { id = "result"; p { +"Result will appear here." } }
                    }

                    div(classes = "tab-panel") {
                        id = "panel-email"
                        form {
                            id = "emailParseForm"
                            attributes["hx-post"] = "/htmx/parse-email"
                            attributes["hx-target"] = "#emailResult"
                            attributes["hx-swap"] = "innerHTML"
                            attributes["hx-indicator"] = "#emailIndicator"

                            div(classes = "file-upload-row") {
                                label(classes = "file-label") {
                                    htmlFor = "emlFileInput"
                                    +"Upload .eml file"
                                }
                                input(type = InputType.file, classes = "visually-hidden") {
                                    id = "emlFileInput"
                                    attributes["accept"] = ".eml,.txt,message/rfc822"
                                }
                                span(classes = "file-status") {
                                    id = "emlFileStatus"
                                    +"Or paste raw HTML / .eml below"
                                }
                            }

                            label { htmlFor = "emailSender"; +"From (Optional for .eml)" }
                            input(type = InputType.text, name = "sender") {
                                id = "emailSender"; placeholder = "e.g., alerts@hdfcbank.bank.in"
                            }

                            label { htmlFor = "emailSubject"; +"Subject (Optional for .eml)" }
                            input(type = InputType.text, name = "subject") {
                                id = "emailSubject"; placeholder = "e.g., Account update for your Bank A/c"
                            }

                            label { htmlFor = "rawEmail"; +"Email HTML or Raw .eml" }
                            textArea {
                                id = "rawEmail"
                                name = "rawEmail"
                                rows = "9"
                                placeholder = "Paste raw HTML snippet, quoted-printable body, or full .eml message"
                                required = true
                            }

                            input(type = InputType.hidden, name = "timestamp") { id = "emailTimestamp" }

                            button(type = ButtonType.submit) { +"Parse Email" }
                            span("spinner") { id = "emailIndicator" }
                        }

                        div(classes = "card") { id = "emailResult"; p { +"Email result will appear here." } }
                    }

                    // Report Modal
                    div(classes = "modal") {
                        id = "reportModal"
                        div(classes = "modal-content") {
                            h3 { +"Report Parsing Issue" }

                            // Display what was parsed
                            div(classes = "parsed-info") {
                                id = "parsedInfo"
                                h4 { +"What we detected:" }
                                div { id = "parsedDetails" }
                            }

                            form {
                                id = "reportForm"
                                h4 { +"What did you expect?" }

                                label { htmlFor = "expected_amount"; +"Expected Amount" }
                                input(type = InputType.number, name = "expected_amount") {
                                    id = "expected_amount"
                                    placeholder = "Enter amount (leave empty if not a transaction)"
                                    step = "0.01"
                                }

                                label { htmlFor = "expected_type"; +"Expected Type" }
                                select {
                                    id = "expected_type"
                                    name = "expected_type"
                                    option { value = ""; +"Select type..." }
                                    option { value = "INCOME"; +"Income" }
                                    option { value = "EXPENSE"; +"Expense" }
                                }

                                label { htmlFor = "expected_merchant"; +"Expected Merchant" }
                                input(type = InputType.text, name = "expected_merchant") {
                                    id = "expected_merchant"
                                    placeholder = "Enter merchant name"
                                }

                                label { htmlFor = "user_note"; +"Additional Notes (Optional)" }
                                textArea {
                                    id = "user_note"
                                    name = "user_note"
                                    placeholder = "Any additional information that might help..."
                                    rows = "3"
                                }

                                div(classes = "modal-buttons") {
                                    button(type = ButtonType.button) {
                                        attributes["onclick"] = "hideReportModal()"
                                        +"Cancel"
                                    }
                                    button(type = ButtonType.button) {
                                        attributes["onclick"] = "submitReport()"
                                        +"Submit Report"
                                    }
                                }
                            }

                            div { id = "reportStatus" }
                        }
                    }

                    siteFooter()

                    script {
                        unsafe { +"""
                            (function(){
                              var ts = document.getElementById('timestamp');
                              var emailTs = document.getElementById('emailTimestamp');
                              function setTs(){
                                var now = Date.now();
                                if (ts) ts.value = now;
                                if (emailTs) emailTs.value = now;
                              }
                              setTs();
                              document.addEventListener('htmx:configRequest', function(){ setTs(); });

                              window.switchParseTab = function(tab) {
                                var isEmail = (tab === 'email');
                                document.getElementById('tab-sms').classList.toggle('active', !isEmail);
                                document.getElementById('tab-email').classList.toggle('active', isEmail);
                                document.getElementById('panel-sms').classList.toggle('active', !isEmail);
                                document.getElementById('panel-email').classList.toggle('active', isEmail);
                              };

                              // Parse URL parameters (supports both hash and query params)
                              function parseUrlParams() {
                                const params = {};

                                // Parse hash parameters
                                if (window.location.hash) {
                                  const hashParams = window.location.hash.substring(1);
                                  const pairs = hashParams.split('&');
                                  pairs.forEach(pair => {
                                    const [key, value] = pair.split('=');
                                    if (key && value) {
                                      params[key] = decodeURIComponent(value.replace(/\+/g, ' '));
                                    }
                                  });
                                }

                                // Parse query parameters (override hash params if both exist)
                                const searchParams = new URLSearchParams(window.location.search);
                                searchParams.forEach((value, key) => {
                                  params[key] = value;
                                });

                                return params;
                              }

                              // Auto-fill form and optionally parse on page load
                              window.addEventListener('DOMContentLoaded', function() {
                                const params = parseUrlParams();

                                // Fill sender field
                                if (params.sender) {
                                  const senderField = document.getElementById('sender');
                                  if (senderField) {
                                    senderField.value = params.sender;
                                  }
                                }

                                // Fill message field
                                if (params.message) {
                                  const messageField = document.getElementById('smsBody');
                                  if (messageField) {
                                    messageField.value = params.message;
                                  }
                                }

                                // Auto-parse if requested
                                if (params.autoparse === 'true' && params.sender && params.message) {
                                  // Small delay to ensure HTMX is ready
                                  setTimeout(function() {
                                    const form = document.querySelector('form[hx-post="/htmx/parse"]');
                                    if (form) {
                                      htmx.trigger(form, 'submit');
                                    }
                                  }, 100);
                                }

                                // Clear URL parameters after processing (cleaner URL)
                                if (params.tab === 'email') {
                                  window.switchParseTab('email');
                                }

                                var emlInput = document.getElementById('emlFileInput');
                                if (emlInput) {
                                  emlInput.addEventListener('change', function(evt) {
                                    var file = evt.target.files && evt.target.files[0];
                                    if (!file) return;
                                    var statusEl = document.getElementById('emlFileStatus');
                                    if (statusEl) statusEl.textContent = 'Loaded: ' + file.name;
                                    var reader = new FileReader();
                                    reader.onload = function(loadEvent) {
                                      var content = (loadEvent.target && typeof loadEvent.target.result === 'string') ? loadEvent.target.result : '';
                                      var rawField = document.getElementById('rawEmail');
                                      if (rawField) {
                                        rawField.value = content;
                                      }
                                      var emailForm = document.getElementById('emailParseForm');
                                      if (emailForm && typeof htmx !== 'undefined') {
                                        setTs();
                                        htmx.trigger(emailForm, 'submit');
                                      }
                                    };
                                    reader.readAsText(file);
                                  });
                                }

                                if (Object.keys(params).length > 0) {
                                  const cleanUrl = window.location.pathname;
                                  window.history.replaceState({}, document.title, cleanUrl);
                                }
                              });
                            })();

                            function showReportModal() {
                                // Show the modal
                                document.getElementById('reportModal').classList.add('show');

                                // Display parsed data in the modal
                                const parsedDetails = document.getElementById('parsedDetails');

                                const raw = document.getElementById('parsed_result').value;
                                parsedDetails.textContent = '';
                                if (!raw) {
                                    const p = document.createElement('p');
                                    p.className = 'no-transaction';
                                    p.textContent = 'No transaction details detected';
                                    parsedDetails.appendChild(p);
                                    return;
                                }
                                let parsed;
                                try {
                                    parsed = JSON.parse(raw);
                                } catch (e) {
                                    const p = document.createElement('p');
                                    p.className = 'no-transaction';
                                    p.textContent = 'Error parsing transaction details';
                                    parsedDetails.appendChild(p);
                                    return;
                                }
                                if (!parsed || typeof parsed.amount !== 'number') {
                                    const p = document.createElement('p');
                                    p.className = 'no-transaction';
                                    p.textContent = 'No transaction details detected';
                                    parsedDetails.appendChild(p);
                                    return;
                                }

                                function addInfoRow(label, value) {
                                    const row = document.createElement('div');
                                    row.className = 'info-row';
                                    const labelEl = document.createElement('span');
                                    labelEl.className = 'info-label';
                                    labelEl.textContent = label;
                                    const valueEl = document.createElement('span');
                                    valueEl.className = 'info-value';
                                    valueEl.textContent = value;
                                    row.appendChild(labelEl);
                                    row.appendChild(valueEl);
                                    parsedDetails.appendChild(row);
                                }

                                addInfoRow('Amount:',
                                    parsed.currency === 'INR' || !parsed.currency
                                        ? '₹' + parsed.amount.toLocaleString('en-IN')
                                        : parsed.currency + ' ' + parsed.amount.toLocaleString());
                                if (parsed.type) {
                                    addInfoRow('Type:', parsed.type);
                                }
                                if (parsed.merchant) {
                                    addInfoRow('Merchant:', parsed.merchant);
                                }
                            }

                            function hideReportModal() {
                                document.getElementById('reportModal').classList.remove('show');
                                document.getElementById('reportForm').reset();
                                document.getElementById('reportStatus').innerHTML = '';
                                document.getElementById('parsedDetails').innerHTML = '';
                            }

                            async function submitReport() {
                                const senderId = document.getElementById('parsed_sender').value;
                                const message = document.getElementById('parsed_message').value;
                                const parsedResultStr = document.getElementById('parsed_result').value;

                                const amount = document.getElementById('expected_amount').value;
                                const type = document.getElementById('expected_type').value;
                                const merchant = document.getElementById('expected_merchant').value;
                                const userNote = document.getElementById('user_note').value;

                                const userExpected = {
                                    amount: amount ? parseFloat(amount) : null,
                                    type: type || null,
                                    merchant: merchant || null,
                                    isTransaction: !!(amount || type || merchant)
                                };

                                const requestBody = {
                                    senderId: senderId,
                                    message: message,
                                    parsedResult: parsedResultStr ? JSON.parse(parsedResultStr) : null,
                                    userExpected: userExpected,
                                    userNote: userNote || null
                                };

                                // Same wrapper structure the old innerHTML strings
                                // produced, rebuilt as text nodes (SEC-001).
                                function showStatus(text, success) {
                                    const status = document.getElementById('reportStatus');
                                    status.textContent = '';
                                    const el = document.createElement('div');
                                    if (success) {
                                        el.className = 'success-msg';
                                    } else {
                                        el.style.color = '#ef4444';
                                    }
                                    el.textContent = text;
                                    status.appendChild(el);
                                }

                                try {
                                    const response = await fetch('/api/report', {
                                        method: 'POST',
                                        headers: { 'Content-Type': 'application/json' },
                                        body: JSON.stringify(requestBody)
                                    });

                                    const result = await response.json();

                                    if (result.success) {
                                        showStatus('Report submitted successfully! Thank you for your feedback.', true);
                                        setTimeout(hideReportModal, 2000);
                                    } else {
                                        showStatus('Error: ' + result.message, false);
                                    }
                                } catch (error) {
                                    showStatus('Failed to submit report. Please try again.', false);
                                }
                            }
                        """ }
                    }
                }
            }
        }
    }

    fun FlowContent.renderParseResult(parsed: ParsedTransaction?, senderId: String = "", message: String = "") {
        if (parsed == null) {
            div { p { +"No transaction detected." } }
            return
        }
        div {
            h3 { +"Parsed Transaction" }
            div(classes = "row") { div { +"Bank" }; div { +parsed.bankName } }
            div(classes = "row") { div { +"Type" }; div { +parsed.type.name } }
            // Currency-tagged, never a bare number: the registry now parses
            // non-INR banks (LKR since #658), so the code must travel with the
            // amount.
            div(classes = "row") { div { +"Amount" }; div { +"${parsed.currency} ${parsed.amount.toPlainString()}" } }
            if (parsed.merchant != null) {
                div(classes = "row") { div { +"Merchant" }; div { +parsed.merchant!! } }
            }
            if (parsed.reference != null) {
                div(classes = "row") { div { +"Reference" }; div { +parsed.reference!! } }
            }
            if (parsed.accountLast4 != null) {
                div(classes = "row") { div { +"Account Last 4" }; div { +parsed.accountLast4!! } }
            }
            if (parsed.balance != null) {
                div(classes = "row") { div { +"Balance" }; div { +parsed.balance!!.toPlainString() } }
            }
            if (parsed.creditLimit != null) {
                div(classes = "row") { div { +"Available Limit" }; div { +parsed.creditLimit!!.toPlainString() } }
            }
            div(classes = "row") { div { +"From Card" }; div { +(if (parsed.isFromCard) "Yes" else "No") } }
            details {
                summary { +"Raw SMS" }
                pre { +parsed.smsBody }
            }

            // Report Issue button
            button(classes = "report-btn") {
                attributes["onclick"] = "showReportModal()"
                +"Report Issue"
            }
        }

        // Hidden data for the report form
        input(type = InputType.hidden) { id = "parsed_sender"; value = senderId }
        input(type = InputType.hidden) { id = "parsed_message"; value = message }
        input(type = InputType.hidden) { id = "parsed_result"; value = if (parsed != null) Json.encodeToString(JsonObject.serializer(), buildJsonObject {
            put("amount", parsed.amount.toDouble())
            put("currency", parsed.currency)
            put("type", parsed.type.name)
            parsed.merchant?.let { put("merchant", it) }
        }) else "" }
    }

    private val webDateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    fun FlowContent.renderEmailParseResult(
        result: EmailParseResult,
        senderInput: String = "",
        subjectInput: String = "",
        rawEmailInput: String = ""
    ) {
        val parsed = result.transaction
        if (parsed == null) {
            div {
                p { +"No email transaction detected." }
                if (result.normalizedText.isNotBlank()) {
                    details {
                        summary { +"Extracted Plain Text" }
                        pre { +result.normalizedText }
                    }
                }
            }
            return
        }

        val formattedTime = Instant.ofEpochMilli(parsed.timestamp)
            .atZone(ZoneId.systemDefault())
            .format(webDateTimeFormatter)
        val timeNote = if (result.usedBodyDateOnly) " (body date)" else ""

        div {
            h3 { +"Parsed Email Transaction" }
            div(classes = "row") { div { +"Bank" }; div { +parsed.bankName } }
            div(classes = "row") { div { +"Type" }; div { +parsed.type.name } }
            div(classes = "row") { div { +"Amount" }; div { +"${parsed.currency} ${parsed.amount.toPlainString()}" } }
            if (parsed.merchant != null) {
                div(classes = "row") { div { +"Merchant" }; div { +parsed.merchant!! } }
            }
            if (parsed.reference != null) {
                div(classes = "row") { div { +"Reference" }; div { +parsed.reference!! } }
            }
            if (parsed.accountLast4 != null) {
                div(classes = "row") { div { +"Account Last 4" }; div { +parsed.accountLast4!! } }
            }
            if (parsed.fromAccount != null) {
                div(classes = "row") { div { +"From Account" }; div { +parsed.fromAccount!! } }
            }
            if (parsed.toAccount != null) {
                div(classes = "row") { div { +"To Account" }; div { +parsed.toAccount!! } }
            }
            div(classes = "row") { div { +"Date / Time" }; div { +"$formattedTime$timeNote" } }
            div(classes = "row") { div { +"From Card" }; div { +(if (parsed.isFromCard) "Yes" else "No") } }

            details {
                summary { +"Extracted Plain Text" }
                pre { +result.normalizedText }
            }

            button(classes = "report-btn") {
                attributes["onclick"] = "showReportModal()"
                +"Report Issue"
            }
        }

        val resolvedSender = parsed.sender.ifBlank { senderInput }.ifBlank { "email" }
        val resolvedMessage = buildString {
            if (subjectInput.isNotBlank()) append("Subject: ").append(subjectInput).append('\n')
            append(result.normalizedText.ifBlank { rawEmailInput })
        }
        input(type = InputType.hidden) { id = "parsed_sender"; value = resolvedSender }
        input(type = InputType.hidden) { id = "parsed_message"; value = resolvedMessage }
        input(type = InputType.hidden) { id = "parsed_result"; value = Json.encodeToString(JsonObject.serializer(), buildJsonObject {
            put("amount", parsed.amount.toDouble())
            put("currency", parsed.currency)
            put("type", parsed.type.name)
            parsed.merchant?.let { put("merchant", it) }
        }) }
    }
}


