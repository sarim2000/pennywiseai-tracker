#!/usr/bin/env python3
"""Bundle the iPhone subset of PennyWise's existing Android institution logos."""

import argparse
import json
import re
import unicodedata
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ANDROID_ICONS = ROOT / "app/src/main/java/com/pennywiseai/tracker/ui/icons/BrandIcons.kt"
ANDROID_ASSETS = ROOT / "app/src/main/res/drawable-nodpi"
# Feeds only the frozen legacy app (iosApp/Legacy); the rebuilt app gets its logos
# from core/resources (M6.4).
OUTPUT = ROOT / "iosApp/Legacy/iosApp/BankLogos"

# Explicit allowlist of the bank, card issuer and mobile-money artwork already in
# the Android account mapping. Ordinary merchant artwork stays out of this bundle.
BANK_ASSETS = set("""
    adcb alinma_bank amex au_bank axis_bank bancolombia bandhan_bank bank_of_baroda
    bank_of_india banque_misr canara_bank cbe_bank central_bank_of_india charles_schwab
    cib_egypt citi_bank citizens_bank city_union_bank dbs_bank discover emirates_nbd
    equitas_bank everest_bank fab_bank federal_bank hdfc_bank hsbc_bank huntington_bank
    icici_bank idfc_first_bank indian_bank indian_overseas_bank indusind_bank ippb
    jupiter_bank karnataka_bank kerala_gramin_bank kotak_mahindra_bank laxmi_sunrise_bank
    liv_bank lumbini_bikash_bank machhapuchchhre_bank mashreq_bank mpesa
    navy_federal nbe nepal_bank nepal_sbi_bank nmb_bank priorbank punjab_national_bank
    rbl_bank saraswat_bank sbi selcom_pesa siddhartha_bank south_indian_bank
    standard_chartered tigo_pesa union_bank yes_bank
""".split())

# Exact aliases used for institutions named differently by bank parsers or the
# account editor. Keep variants explicit so unrelated user-entered names fall back.
ADDITIONAL_ALIASES = {
    "Abu Dhabi Commercial Bank": "adcb",
    "Alinma Bank": "alinma_bank",
    "AU Small Finance Bank": "au_bank",
    "Commercial International Bank Egypt": "cib_egypt",
    "Equitas Small Finance Bank": "equitas_bank",
    "First Abu Dhabi Bank": "fab_bank",
    "HSBC Bank": "hsbc_bank",
    "Jupiter Bank": "jupiter_bank",
    "Kotak Bank": "kotak_mahindra_bank",
    "Laxmi Sunrise Bank": "laxmi_sunrise_bank",
    "Liv": "liv_bank",
    "Mashreq Bank": "mashreq_bank",
    "Navy Federal Credit Union": "navy_federal",
    "Saraswat Co-operative Bank": "saraswat_bank",
    "SBI Card": "sbi",
    "Standard Chartered Bank": "standard_chartered",
    "Standard Chartered Bangladesh": "standard_chartered",
}


def key(value: str) -> str:
    decomposed = unicodedata.normalize("NFKD", value.casefold())
    return " ".join(re.sub(r"[\W_]+", " ", "".join(
        character for character in decomposed if not unicodedata.combining(character)
    )).split())


def expected_files() -> dict[str, bytes]:
    aliases: dict[str, str] = {}

    def add_alias(label: str, asset: str) -> None:
        normalized = key(label)
        previous = aliases.setdefault(normalized, asset)
        if previous != asset:
            raise ValueError(f"Conflicting bank artwork for {label!r}: {previous} and {asset}")

    android = ANDROID_ICONS.read_text()
    declarations = re.findall(r'^\s*"([^"]+)" to R\.drawable\.ic_brand_(\w+),', android, re.MULTILINE)
    used_assets = {asset for _, asset in declarations if asset in BANK_ASSETS}
    if used_assets != BANK_ASSETS:
        raise ValueError(f"Bank artwork no longer mapped in Android: {sorted(BANK_ASSETS - used_assets)}")
    for label, asset in declarations:
        # Android currently reuses NMB's asset for the unrelated Nabil Bank.
        if asset in BANK_ASSETS and (label, asset) != ("nabil bank", "nmb_bank"):
            add_alias(label, asset)
    for label, asset in ADDITIONAL_ALIASES.items():
        if asset not in used_assets:
            raise ValueError(f"Unknown Android bank artwork: {asset}")
        add_alias(label, asset)
    files = {
        f"ic_brand_{asset}.png": (ANDROID_ASSETS / f"ic_brand_{asset}.png").read_bytes()
        for asset in sorted(used_assets)
    }
    files["aliases.json"] = (json.dumps(aliases, sort_keys=True, indent=2) + "\n").encode()
    return files


def main() -> None:
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--check", action="store_true", help="Check bundle contents without writing files")
    args = cli.parse_args()
    files = expected_files()
    stale = {path.name for path in OUTPUT.glob("ic_brand_*.png")} - files.keys()
    if stale:
        cli.error(f"Remove obsolete generated bank artwork: {', '.join(sorted(stale))}")
    if args.check:
        differing = [
            name for name, data in files.items()
            if not (OUTPUT / name).is_file() or (OUTPUT / name).read_bytes() != data
        ]
        if differing:
            cli.error(f"iPhone bank assets differ from Android sources: {', '.join(differing)}")
    else:
        OUTPUT.mkdir(parents=True, exist_ok=True)
        for name, contents in files.items():
            (OUTPUT / name).write_bytes(contents)


if __name__ == "__main__":
    main()
