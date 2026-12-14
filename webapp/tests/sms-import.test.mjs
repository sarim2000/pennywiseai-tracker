import test from 'node:test';
import assert from 'node:assert/strict';

import {
  POSSIBLY_NON_BANKING,
  bankNameFor,
  bankSmsVerdict,
  decodeXmlEntities,
  parseBankSms,
  parseSmsMessages,
  parseSmsText,
  parseSmsXml,
  parseStatedBalance,
  smsMessagesToTransactions,
} from '../js/sms-import.js';
import { buildSmsPreview, smsSelectionSummary } from '../js/screens/import.js';

test('XML exports are read with their sender and timestamp', () => {
  const xml = `<?xml version="1.0"?>
    <smses count="2">
      <sms protocol="0" address="HDFCBK" date="1762348800000" type="1"
           body="Rs.450.00 debited from A/c XX4821 at Swiggy on 12-11-26 &amp; thanks" />
      <sms protocol="0" address="ICICIB" date="1762435200000" type="1"
           body="Rs 85,000 credited to your account ending 9033 from ACME" />
      <sms protocol="0" address="VM-OTP" date="1762435200000" type="1" body="" />
    </smses>`;
  const messages = parseSmsXml(xml);
  assert.equal(messages.length, 2);
  assert.equal(messages[0].sender, 'HDFCBK');
  assert.equal(messages[0].timestamp, 1762348800000);
  assert.match(messages[0].body, /& thanks/);
  assert.equal(decodeXmlEntities('&lt;b&gt; &#39;hi&#39; &#x1F600;'), "<b> 'hi' 😀");
});

test('plain text lines become messages, with an optional sender prefix', () => {
  const messages = parseSmsText('HDFCBK: Rs 450 debited at Swiggy\nRs 200 credited from Acme\n\n');
  assert.equal(messages.length, 2);
  assert.equal(messages[0].sender, 'HDFCBK');
  assert.equal(messages[0].body, 'Rs 450 debited at Swiggy');
  assert.equal(messages[1].sender, '');
});

test('parseSmsMessages picks XML or text', () => {
  assert.equal(parseSmsMessages('<sms address="A" body="x" />').length, 1);
  assert.equal(parseSmsMessages('Rs 1 debited at X').length, 1);
});

test('a debit SMS becomes an expense with merchant, category and account tail', () => {
  const draft = parseBankSms('Rs.450.00 debited from A/c XX4821 at Swiggy on 12-11-26', {
    defaultCurrency: 'INR',
  });
  assert.ok(draft);
  assert.equal(draft.type, 'EXPENSE');
  assert.equal(draft.amountMinor, 45000);
  assert.equal(draft.currency, 'INR');
  assert.equal(draft.merchant, 'Swiggy');
  assert.equal(draft.category, 'Food & Dining');
  assert.equal(draft.accountLast4, '4821');
  assert.match(draft.dateTime, /^2026-11-12/);
});

test('a credit SMS becomes income', () => {
  const draft = parseBankSms('Rs 85,000 credited to your account ending 9033 from ACME CORP', {
    defaultCurrency: 'INR',
  });
  assert.ok(draft);
  assert.equal(draft.type, 'INCOME');
  assert.equal(draft.amountMinor, 8500000);
  assert.equal(draft.merchant, 'ACME CORP');
  assert.equal(draft.category, 'Income');
});

test('card purchases and dollar messages keep their currency', () => {
  const card = parseBankSms('INR 1,234.50 spent on HDFC Bank Credit Card ending 1234 at AMAZON on 05/11/2026');
  assert.equal(card.type, 'EXPENSE');
  assert.equal(card.amountMinor, 123450);
  assert.equal(card.merchant, 'AMAZON');
  assert.equal(card.accountLast4, '1234');

  const usd = parseBankSms('$99.00 spent at Apple Store on 12/11/2026', { defaultCurrency: 'INR' });
  assert.equal(usd.currency, 'USD');
  assert.equal(usd.amountMinor, 9900);
  assert.equal(usd.merchant, 'Apple Store');
});

test('a stated balance is read from the message', () => {
  assert.deepEqual(parseStatedBalance('Rs.450 debited at Swiggy. Avl Bal INR 12,345.67'), {
    amountMinor: 1234567,
    currency: 'INR',
  });
  assert.deepEqual(parseStatedBalance('INR 500 credited. Available Balance: Rs 9,000.50'), {
    amountMinor: 900050,
    currency: 'INR',
  });
  assert.equal(parseStatedBalance('Rs 450 debited at Swiggy'), null);
});

test('a draft carries the balance its SMS states', () => {
  const draft = parseBankSms('Rs.450 debited from A/c XX4821 at Swiggy on 12-11-26. Avl Bal INR 12,345.67');
  assert.deepEqual(draft.statedBalance, {
    amountMinor: 1234567,
    currency: 'INR',
    asOf: draft.dateTime,
  });
  assert.equal(parseBankSms('Rs 450 debited at Swiggy').statedBalance, null);
});

test("the bank's clearing boilerplate is not read as the merchant", () => {
  const draft = parseBankSms(
    'INR 5,000.00 credited to your account on 01-10-26. Cheque deposits in A/C are subject to clearing',
  );
  assert.ok(draft);
  assert.notEqual(draft.merchant, 'clearing');
  assert.equal(draft.merchant, 'Bank SMS');
});

test('a same-day SMS row matches the backup row it came from, even with another merchant text', () => {
  const preview = buildSmsPreview(
    'HDFCBK: Rs 5,000.00 credited to your account on 01-10-26',
    'test.txt',
    'INR',
    [
      {
        dateTime: '2026-10-01T09:00',
        amountMinor: 500000,
        currency: 'INR',
        type: 'INCOME',
        merchant: 'ACME CORP',
        smsBody: '',
      },
    ],
  );
  assert.equal(preview.drafts[0].duplicate, true);
  assert.equal(preview.drafts[0].canBackfill, true);
});

test('a credit card bill payment confirmation is not income', () => {
  for (const message of [
    'Payment of INR 5000.00 has been received towards your Axis Bank Credit Card 123456 on 12-11-2026 - Axis Bank',
    'Payment of Rs 26,266.00 has been received on your ICICI Bank Credit Card XX9006 through Bharat Bill Payment System on 06-DEC-25.',
    'Payment of Rs 5000 has been successfully credited towards your ICICI Bank Credit Card. Settled in 3 seconds - CRED',
  ]) {
    const verdict = bankSmsVerdict(message);
    assert.equal(verdict.draft, null, message.slice(0, 40));
    assert.equal(verdict.reason, 'credit card bill payment');
  }
  // A card purchase is still an expense.
  assert.equal(parseBankSms('INR 5000 spent on IndusInd Card 123456 on 12-11-2026 at Shop').type, 'EXPENSE');
});

test('NACH mandate notices are skipped', () => {
  const verdict = bankSmsVerdict(
    'Auto Pay  HDFC Bank NACH Mandate : Rs. 5000.00 UMRN:HDFC1234567890123456 To:HDFC LTD Freq MON received today for processing.',
  );
  assert.equal(verdict.draft, null);
  assert.equal(verdict.reason, 'mandate notification');
});

test('a skipped message says why', () => {
  assert.equal(bankSmsVerdict('Rs 450 debited at Swiggy').reason, null);
  assert.equal(bankSmsVerdict('').reason, 'empty message');
  assert.equal(bankSmsVerdict('123456 is your OTP. Do not share.').reason, 'OTP or code message');
  assert.equal(
    bankSmsVerdict('Instant loan of Rs 50,000 on your card. Click to avail. Offer ends soon').reason,
    'offer or promo, no transaction verb',
  );
  assert.equal(bankSmsVerdict('Your account has been updated').reason, 'no amount found');
  assert.equal(bankSmsVerdict('Rs 500 is your minimum due').reason, 'no debit/credit word');
  const skipped = smsMessagesToTransactions([{ body: 'Rs 500 is your minimum due' }]);
  assert.equal(skipped.skippedByBank.get(POSSIBLY_NON_BANKING)[0].reason, 'no debit/credit word');
});

test('OTP, promo and non-transaction messages are skipped', () => {
  assert.equal(parseBankSms('123456 is your OTP for a transaction of Rs 500. Do not share.'), null);
  assert.equal(parseBankSms('Get Rs 100 cashback on your next order'), null);
  assert.equal(parseBankSms('Your account was debited'), null, 'no amount');
  assert.equal(parseBankSms('Rs 500 is your minimum due'), null, 'no debit/credit word');
  assert.equal(parseBankSms(''), null);
});

test('an instant-loan offer is not parsed as income', () => {
  const offer =
    'Your unplanned expenses are now covered with an instant loan of Rs. 50,000 at 1.5 % pm on Axis Bank Credit Card. Offer ends on 31-12-2026. Click to avail https://Axbk.in/AXISMR/UMoFmlNUYqY *T&C Apply';
  assert.equal(parseBankSms(offer), null);
});

test('"credit card" / "debit card" do not decide the direction on their own', () => {
  const credited = parseBankSms('INR 5,000 credited to your HDFC Bank Credit Card ending 1234');
  assert.equal(credited.type, 'INCOME');
  const spent = parseBankSms('Rs 500 spent on HDFC Bank Debit Card at Amazon');
  assert.equal(spent.type, 'EXPENSE');
  // The card's name alone is not a direction.
  assert.equal(parseBankSms('Your Axis Bank Credit Card statement is ready. Total due Rs 1,200'), null);
});

test('a real transaction that also carries a promo line still parses', () => {
  const draft = parseBankSms(
    'Rs 500 spent on HDFC Bank Debit Card at Amazon. Get 5% cashback. Offer ends 31-12-26',
  );
  assert.ok(draft);
  assert.equal(draft.type, 'EXPENSE');
  assert.equal(draft.amountMinor, 50000);
});

test('a multiline ACH debit keeps its merchant, time and account tail', () => {
  const message = 'Debit INR 5000\nAxis Bank A/c 123456\n12-11-26 10:30\nACH-DR-BD-BSE Limited-123456\nSome footer text';
  const draft = parseBankSms(message);
  assert.equal(draft.type, 'EXPENSE');
  assert.equal(draft.amountMinor, 500000);
  assert.equal(draft.merchant, 'BSE Limited');
  assert.equal(draft.accountLast4, '3456');
  assert.equal(draft.dateTime, '2026-11-12T10:30', "the message's own time, not the export's");
  const withTimestamp = parseBankSms(message, { timestamp: new Date(2026, 10, 12, 22, 45).getTime() });
  assert.equal(withTimestamp.dateTime, '2026-11-12T10:30');
});

test('instruction tails and reference tokens stay out of the merchant', () => {
  const draft = parseBankSms(
    'Debit INR 1234.56\nAxis Bank A/c 123456\n12-11-26 10:30\nACH-DR-BD-BSE Limited-TXVN WhatsApp BAL to 917036165000\nNot You? SMS BLOCKALL CustID to 919951860002',
  );
  assert.equal(draft.merchant, 'BSE Limited');
  assert.equal(draft.amountMinor, 123456);
  assert.equal(draft.accountLast4, '3456');
  assert.equal(draft.dateTime, '2026-11-12T10:30');
});

test('an IndusInd card spend keeps its merchant, card tail and 12h time', () => {
  const draft = parseBankSms(
    'INR 5000 spent on IndusInd Card 123456 on 12-11-2026 10:30:45 PM at SWIGGY BANGALORE. Avl Lmt: INR 120000. To dispute, call 1800123456/SMS BLOCK 9561 to 919951860002',
  );
  assert.equal(draft.type, 'EXPENSE');
  assert.equal(draft.amountMinor, 500000);
  assert.equal(draft.merchant, 'SWIGGY BANGALORE');
  assert.equal(draft.accountLast4, '3456');
  assert.equal(draft.dateTime, '2026-11-12T22:30');
});

test('card messages using "used" or "charged" are expenses too', () => {
  const base =
    ' on IndusInd Card 123456 on 12-11-2026 10:30:45 PM at GISMAT ARABIC RESTUARAN. Avl Lmt: INR 120000. To dispute, call 18602677777/SMS BLOCK 9561 to 5676757';
  for (const verb of ['used', 'charged']) {
    const draft = parseBankSms(`INR 5000 ${verb}${base}`);
    assert.ok(draft, `${verb} should parse`);
    assert.equal(draft.type, 'EXPENSE');
    assert.equal(draft.merchant, 'GISMAT ARABIC RESTUARAN');
  }
});

test('a merchant containing "ON" is not cut at it', () => {
  const draft = parseBankSms(
    'INR 5000 spent on IndusInd Card 123456 on 12-11-2026 10:30 PM at M/S ON THE GO CAFE PVT LTD. Avl Lmt: INR 120000',
  );
  assert.equal(draft.merchant, 'M/S ON THE GO CAFE PVT LTD');
});

test('an SBI IMPS credit names the payer after the linked mobile number', () => {
  const draft = parseBankSms(
    'Dear Customer, Your a/c no. XXXXXXXX1234 is credited by Rs.2500.50 on 12-11-26 by a/c linked to mobile XXXXXXXXXX-SAMPLE USER (IMPS Ref no 510048508040).If not done by you, call 1800000000. -SBI',
  );
  assert.equal(draft.type, 'INCOME');
  assert.equal(draft.amountMinor, 250050);
  assert.equal(draft.merchant, 'SAMPLE USER');
  assert.equal(draft.accountLast4, '1234');
});

test('the message timestamp is the date fallback', () => {
  const timestamp = new Date(2026, 10, 7, 18, 45).getTime();
  const draft = parseBankSms('Rs 100 debited at Chai Point', { timestamp });
  assert.equal(draft.dateTime, '2026-11-07T18:45');
});

test('messages become drafts with skip counts', () => {
  const messages = [
    { body: 'Rs 450 debited at Swiggy', timestamp: null },
    { body: '123456 is your OTP. Do not share.', timestamp: null },
    { body: 'Rs 2000 credited from Acme', timestamp: null },
  ];
  const { drafts, skipped, total } = smsMessagesToTransactions(messages, { defaultCurrency: 'INR' });
  assert.equal(total, 3);
  assert.equal(drafts.length, 2);
  assert.equal(skipped, 1);
});

test('drafts keep the original message for the edit screen', () => {
  const { drafts } = smsMessagesToTransactions([{ body: 'Rs 450 debited at Swiggy', sender: 'HDFCBK' }], {
    defaultCurrency: 'INR',
  });
  assert.equal(drafts[0].smsBody, 'Rs 450 debited at Swiggy');
  assert.equal(drafts[0].smsSender, 'HDFCBK');
});

test('sender codes map to bank names', () => {
  assert.equal(bankNameFor('VM-HDFCBK'), 'HDFC Bank');
  assert.equal(bankNameFor('ICICIB'), 'ICICI Bank');
  assert.equal(bankNameFor('SBINB'), 'SBI');
  assert.equal(bankNameFor('', 'Rs 100 debited at Swiggy using your HDFC Bank card'), 'HDFC Bank');
  assert.equal(bankNameFor('ZZZBNK'), POSSIBLY_NON_BANKING);
  assert.equal(bankNameFor(''), POSSIBLY_NON_BANKING);
});

test('unknown senders collapse into one catch-all group', () => {
  const { banks } = smsMessagesToTransactions(
    [
      { body: '123456 is your OTP', sender: 'VM-OTPXYZ' },
      { body: 'Your code is 9999', sender: 'AD-PROMO' },
      { body: 'Rs 450 debited at Swiggy', sender: 'HDFCBK' },
    ],
    { defaultCurrency: 'INR' },
  );
  assert.equal(banks.length, 2);
  const catchAll = banks.find((bank) => bank.bank === POSSIBLY_NON_BANKING);
  assert.equal(banks[banks.length - 1].bank, POSSIBLY_NON_BANKING, 'catch-all sorts last');
  assert.equal(catchAll.messages, 2);
  assert.equal(catchAll.drafts, 0);
  assert.deepEqual([...catchAll.senders].sort(), ['AD-PROMO', 'VM-OTPXYZ']);
});

test('zero-transaction banks are hidden; the catch-all stays inspectable', () => {
  const preview = buildSmsPreview(
    [
      'ICICIB: 123456 is your OTP. Do not share.',
      'HDFCBK: Rs 450 debited at Swiggy on 12-11-26',
      'VM-OTPXYZ: Your verification code is 1111',
    ].join('\n'),
    'test.txt',
    'INR',
    [],
  );
  assert.deepEqual(
    preview.banks.map((bank) => bank.bank),
    ['HDFC Bank', POSSIBLY_NON_BANKING],
  );
  assert.equal(preview.banks.find((bank) => bank.bank === POSSIBLY_NON_BANKING).newCount, 0);
  assert.ok(preview.skippedByBank.get(POSSIBLY_NON_BANKING).length >= 1);
});

test('drafts are grouped per bank with message counts', () => {
  const { banks } = smsMessagesToTransactions(
    [
      { body: 'Rs 450 debited at Swiggy', sender: 'HDFCBK' },
      { body: 'Rs 100 debited at Uber', sender: 'VM-HDFCBK' },
      { body: '123456 is your OTP. Do not share.', sender: 'ICICIB' },
    ],
    { defaultCurrency: 'INR' },
  );
  assert.equal(banks.length, 2);
  assert.equal(banks[0].bank, 'HDFC Bank');
  assert.equal(banks[0].messages, 2);
  assert.equal(banks[0].drafts, 2);
  const icici = banks.find((bank) => bank.bank === 'ICICI Bank');
  assert.equal(icici.drafts, 0);
  assert.equal(icici.messages, 1);
});

test('the SMS preview pre-selects every bank and counts new messages', () => {
  const text = [
    'HDFCBK: Rs 450 debited from A/c XX4821 at Swiggy on 12-11-26',
    'HDFCBK: Rs 200 debited at Uber on 13-11-26',
    'ICICIB: Rs 85,000 credited to your account from ACME',
  ].join('\n');
  const preview = buildSmsPreview(text, 'test.txt', 'INR', []);
  assert.equal(preview.total, 3);
  assert.equal(preview.drafts.length, 3);
  assert.equal(preview.banks.length, 2);
  const hdfc = preview.banks.find((bank) => bank.bank === 'HDFC Bank');
  assert.equal(hdfc.newCount, 2);
  assert.ok(preview.selected.has('HDFC Bank'));
  assert.ok(preview.selected.has('ICICI Bank'));
});

test('the summary follows the selected pills', () => {
  const existing = [
    { dateTime: '2026-11-12T12:00', amountMinor: 45000, currency: 'INR', merchant: 'Swiggy' },
  ];
  const preview = buildSmsPreview(
    [
      'HDFCBK: Rs.450.00 debited from A/c XX4821 at Swiggy on 12-11-26',
      'HDFCBK: Rs 200 debited at Uber on 13-11-26',
      'ICICIB: Rs 85,000 credited to your account from ACME',
      'VM-OTPXYZ: Your verification code is 1111',
    ].join('\n'),
    'test.txt',
    'INR',
    existing,
  );
  // Everything selected.
  assert.deepEqual(smsSelectionSummary(preview), { found: 3, already: 1, fresh: 2, notTransactions: 1 });
  // Only HDFC.
  assert.deepEqual(smsSelectionSummary(preview, new Set(['HDFC Bank'])), {
    found: 2,
    already: 1,
    fresh: 1,
    notTransactions: 0,
  });
  // Only the catch-all: no transactions, just the skipped message.
  assert.deepEqual(smsSelectionSummary(preview, new Set([POSSIBLY_NON_BANKING])), {
    found: 0,
    already: 0,
    fresh: 0,
    notTransactions: 1,
  });
  // Nothing selected.
  assert.deepEqual(smsSelectionSummary(preview, new Set()), {
    found: 0,
    already: 0,
    fresh: 0,
    notTransactions: 0,
  });
});

test('a duplicate whose stored row lacks its SMS can still be imported to backfill it', () => {
  const existing = [
    { dateTime: '2026-11-12T12:00', amountMinor: 45000, currency: 'INR', merchant: 'Swiggy', smsBody: '' },
    { dateTime: '2026-11-13T12:00', amountMinor: 20000, currency: 'INR', merchant: 'Uber', smsBody: 'already there' },
  ];
  const preview = buildSmsPreview(
    'HDFCBK: Rs.450.00 debited from A/c XX4821 at Swiggy on 12-11-26\nHDFCBK: Rs 200 debited at Uber on 13-11-26',
    'test.txt',
    'INR',
    existing,
  );
  const [swiggy, uber] = preview.drafts;
  assert.equal(swiggy.duplicate, true);
  assert.equal(swiggy.canBackfill, true);
  assert.equal(uber.duplicate, true);
  assert.equal(uber.canBackfill, false, 'no point re-importing a row that already has its SMS');
});

test('the SMS preview marks rows already in the ledger', () => {
  const existing = [
    { dateTime: '2026-11-12T12:00', amountMinor: 45000, currency: 'INR', merchant: 'Swiggy' },
  ];
  const preview = buildSmsPreview(
    'HDFCBK: Rs.450.00 debited from A/c XX4821 at Swiggy on 12-11-26\nHDFCBK: Rs 200 debited at Uber on 13-11-26',
    'test.txt',
    'INR',
    existing,
  );
  assert.equal(preview.drafts.filter((draft) => draft.duplicate).length, 1);
  assert.equal(preview.banks[0].newCount, 1);
});
