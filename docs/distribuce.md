# Vydání CartKitu pro Android

Stabilní vydání má tag `vX.Y.Z`, který odpovídá verzi v aplikaci. Distribuuje se univerzální APK s ID `cz.cartkit.app`, strojově čitelný popis `latest.json` a kontrolní součty `SHA256SUMS`.

Otisk release certifikátu (SHA-256): 83e500ace11b84232d25f42a800c6e12e8ac73bdcfebd0099e8ea71965044018

## Ověření staženého vydání

Do prázdné složky stáhněte všechny tři soubory ze stejného stabilního vydání a nastavte `ASSETS` na cestu k této složce. Ověření vyžaduje **Android SDK Build Tools 36.0.0**. Nastavte `ANDROID_HOME` na kořen Android SDK, ve kterém máte tuto verzi nainstalovanou. Pro verzi 1.2.1 spusťte z kořene zdrojového stromu odpovídajícího tagu následující příkaz.

```bash
tools/verify_release_assets.sh "$ASSETS" v1.2.1
```

Skript ověří, že `SHA256SUMS` obsahuje přesně po jednom záznamu pro `cartkit-1.2.1.apk` a `latest.json` a že oba součty souhlasí. Ověří podpis APK a jediný certifikát s otiskem výše a DN `CN=CartKit, C=CZ`. Zkontroluje také oprávnění, jméno balíčku, verzi a údaje v `latest.json`. Otisk certifikátu můžete porovnat i s webem projektu. [Web projektu](https://www.daniel.losak.cz/cartkit) · [Postup sestavení](toolchain.md) · [Testování](testovani.md)

## Jak vzniká vydání

Workflow [release](../.github/workflows/release.yml) sestaví aplikaci ze stabilního tagu a uloží nepodepsané APK, mapping R8 a jejich součty do draftu. Po kontrole porovnáním s lokálním buildem správce uloží mapping a schválený SHA-256 nepodepsaného APK. Skript [sign_release.sh](../tools/sign_release.sh) přijímá tento součet při místním podpisu. Po ověření nahradí pracovní soubory v draftu podepsanou trojicí. [Ověřovací workflow](../.github/workflows/publish.yml) čte skripty z hlavní větve a kontroluje vazbu tagu na vydávaný commit.

## Sada receptů po vydání

Když se v aplikaci změní recepty v `shared/src/androidMain/assets/flyer/recipes/`, vydejte do 24 hodin po vydání APK v datovém repozitáři `cartkit-recepty` podepsanou sadu s vyšší `sequence` z receptů vydaného commitu. Stažená sada s vyšší sekvencí má před přibalenými recepty přednost. Minimální verze aplikace závisí na obsahu sady. Pro recepty s obálkou (`emit.cover`) je `minAppVersionCode` alespoň 10100. CartKit 1.2.1 (10201) používá stejné recepty jako 1.2.0 a odpovídá jim již vydaná sada r3.

## Inventář licencí z minifikovaného APK

Inventář v `androidApp/src/test/resources/licenses-inventory.txt` má tři sloupce oddělené tabulátorem. Každý řádek spojuje souřadnici nebo samostatně přibalenou součást s důkazem v release výstupu a názvem dokumentu v `assets/licenses/`. První část obsahuje i vyřazené vstupy označené pomlčkou. Druhá část pokrývá nativní knihovny, jejich známé statické součásti, modely, písma a data OkHttp.

1. Z kořene repa použijte APK, mapping, lint model varianty release a místní cache ze stejného buildu. Výpis vytvoříte následujícími příkazy. Skript porovnává JARy větve `package` s původními jmény tříd včetně inlinovaných metod v R8 a se skutečnými prostředky APK. U JNI páruje ABI a jméno knihovny po stripování.

   ```bash
   ./gradlew --no-daemon --dependency-verification strict :androidApp:assembleRelease :androidApp:generateReleaseLintVitalReportModel
   python3 -I tools/license_inventory.py > /tmp/cartkit-release-maven.tsv 2> /tmp/cartkit-release-payloads.txt
   awk -F '\t' '/^# Embedded/{exit} !/^#/{print $1 "\t" $2}' androidApp/src/test/resources/licenses-inventory.txt |
     diff -u - /tmp/cartkit-release-maven.tsv
   unzip -Z1 androidApp/build/outputs/apk/release/*.apk
   unzip -Z1 androidApp/build/intermediates/merged_java_res/release/mergeReleaseJavaResource/base.jar
   ```

2. Přeneste první dva sloupce výpisu do první části inventáře. Pro každou novou nebo změněnou souřadnici porovnejte licenční údaje v příslušném POM (případně rodiči) s `LICENSE` a `NOTICE` v původním AAR, vnořeném `classes.jar` nebo JARu. Řádek „jen prostředky“ označuje vstup AAPT2. U varianty „sloučeno z“ skript ověřil přesnou cestu v záznamu slučování. U varianty „ověřit původ“ dohledá správce konkrétní zdroj v `intermediates/merged_res_blame_folder/release/`. V obou případech před přiřazením licence ověří přítomnost prostředku po zmenšení přes `aapt2 dump resources` nad stejným APK. Stejné jméno může dodat více AAR nebo aplikace. U nových pomlček ověřte `usage.txt`, `mapping.txt`, DEX a příspěvky do sloučeného manifestu v `intermediates/manifest_merge_blame_file/release/`. Například JSpecify 1.0.0 má v `usage.txt` všechny čtyři anotace a OSGi manifest je z balení vyloučený. `seeds.txt` obsahuje kořeny zpracování R8 a slouží jako doplňující vodítko.
3. Projděte soubory v `/tmp/cartkit-release-payloads.txt` ve všech ABI. U nového ELF ověřte původ v `jni/` původního AAR, dynamické závislosti a známé vložené knihovny. U přejmenovaných fontů porovnejte SHA-256 se soubory v `res/font/`. Podle výsledku upravte druhou část inventáře a ve třetím sloupci přiřaďte soubor s licencí. Uložte celý příslušný upstream NOTICE. Aktualizujte kořenový `NOTICE` a hash zkontrolovaného APK v záhlaví inventáře.
4. Spusťte test katalogu, po doplnění assetů znovu sestavte release a ověřte bajtovou shodu každého textu v katalogu s APK.

   ```bash
   ./gradlew --no-daemon --dependency-verification strict :androidApp:testDebugUnitTest --tests '*LicenseCatalogTest' :androidApp:assembleRelease
   python3 -I - <<'PY'
   from pathlib import Path
   from zipfile import ZipFile
   root = Path("androidApp/src/main/assets/licenses")
   apk, = Path("androidApp/build/outputs/apk/release").glob("*.apk")
   with ZipFile(apk) as package:
       prefix = "assets/licenses/"
       documents = {p.removeprefix(prefix): package.read(p) for p in package.namelist()
                    if p.startswith(prefix) and p.endswith(".txt")}
       assert documents == {p.name: p.read_bytes() for p in root.glob("*.txt")}
       assert documents["Jakarta Inject-Apache-2.0.txt"].endswith(package.read("META-INF/NOTICE.md"))
   PY
   ```
