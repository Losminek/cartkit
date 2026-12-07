# Závislosti a licence

Verze pluginů a knihoven použitých k sestavení určuje [katalog Gradlu](../gradle/libs.versions.toml). Kontrolní součty stažených artefaktů jsou ve [verifikačních metadatech](../gradle/verification-metadata.xml). Předepsané prostředí a příkaz pro strict build uvádí [postup sestavení](toolchain.md).

Složení výsledného APK závisí také na R8, sloučených prostředcích, nativních knihovnách a staticky přibaleném kódu. [Inventář](../androidApp/src/test/resources/licenses-inventory.txt) přiřazuje doklad přítomnosti a příslušný licenční text ke každé položce. Pomlčka označuje vyřazený vstup. Texty uživatel najde v Nastavení aplikace. [Přehled atribucí](../NOTICE) · [Licenční texty v APK](../androidApp/src/main/assets/licenses/)
