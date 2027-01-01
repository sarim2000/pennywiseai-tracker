package com.pennywiseai.tracker.data.email

import com.pennywiseai.tracker.data.email.SenderProof.FAIL
import com.pennywiseai.tracker.data.email.SenderProof.PASS
import com.pennywiseai.tracker.data.email.SenderProof.UNKNOWN
import org.junit.Assert.assertEquals
import org.junit.Test

class SenderProofTest {
    private val bank = "Bank Alerts <alerts@hdfcbank.net>"

    private fun check(expected: SenderProof, results: String?, from: String = bank) =
        assertEquals("$results / $from", expected, SenderProof.of(results, from))

    @Test
    fun `Gmail's pass for the From domain or its parent counts, folded lines and comments included`() {
        val pass = "mx.google.com;\r\n       dkim=pass header.i=@hdfcbank.net header.s=s1 header.b=\"ab/c\";\r\n" +
            "       spf=pass (google.com: domain of x@hdfcbank.net designates 192.0.2.1 as permitted sender) smtp.mailfrom=x@hdfcbank.net;\r\n" +
            "       dmarc=pass (p=REJECT sp=REJECT dis=NONE) header.from=hdfcbank.net"
        check(PASS, pass)
        check(PASS, pass, "alerts@mail.hdfcbank.net")
        check(PASS, "$pass; dara=pass header.i=@example.com")
    }

    @Test
    fun `a pass for another domain is a fail`() {
        check(FAIL, "mx.google.com; dmarc=pass header.from=evil.example")
        check(FAIL, "mx.google.com; dmarc=pass header.from=bank.net")
        check(FAIL, "mx.google.com; dmarc=pass header.from=mail.hdfcbank.net")
        check(FAIL, "mx.google.com; dmarc=pass header.from=evil.example", "x@evil.example (<alerts@hdfcbank.net>)")
    }

    @Test
    fun `an explicit fail is a fail, anything unsaid is unknown`() {
        check(FAIL, "mx.google.com; dmarc=fail (p=NONE) header.from=hdfcbank.net")
        check(UNKNOWN, null)
        check(UNKNOWN, "")
        check(UNKNOWN, "mx.google.com; spf=pass smtp.mailfrom=x@hdfcbank.net")
        check(UNKNOWN, "mx.google.com; dmarc=temperror header.from=hdfcbank.net")
        check(UNKNOWN, "mx.google.com; dmarc=pass")
    }

    @Test
    fun `results another server or the sender wrote are not believed`() {
        check(UNKNOWN, "mx.evil.example; dmarc=pass header.from=hdfcbank.net")
        check(UNKNOWN, "mx.google.com.evil.example; dmarc=pass header.from=hdfcbank.net")
        // Written into the bounce address, which Gmail repeats in its own header.
        check(UNKNOWN, "mx.google.com; spf=pass (domain of \"a) ; dmarc=pass header.from=hdfcbank.net (\"@evil.example) smtp.mailfrom=x; dmarc=fail header.from=hdfcbank.net")
        check(UNKNOWN, "mx.google.com; spf=pass (domain of \"; dmarc=pass header.from=hdfcbank.net\"@evil.example) smtp.mailfrom=x")
    }
}
