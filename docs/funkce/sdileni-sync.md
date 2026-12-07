# Funkce: sdílení a sync

**Milník:** sdílení textu a QR v M2, sync po 1.0. **Stav:** návrh 2026-12-04 (D7).

## 1. Teď (M2)

Sdílení a import textu a QR, viz [seznamy.md](seznamy.md) §2. Žádný server.

## 2. Příprava na sync (od M0)

- Model podle [architektury](../architektura.md) §2: UUID, `updatedAt`, tombstony.
- `ChangeSet` = entity změněné od času T. Sloučení je last-writer-wins na entitu (u `ListItem`
  případně na pole `checked` zvlášť, aby se nepřepisovalo odškrtnutí z druhého telefonu).
- Formát `ChangeSet` = stejný JSON jako záloha. Sync je tedy „záloha + sloučení“ nad sdíleným
  úložištěm.

Volby prodejny (`chainBranch`) se nejprve sloučí podle UUID. Rozhoduje novější
`updatedAt`, při shodě vyšší `rev`. Pokud pak pro stejný `chainId` zůstane více aktivních
UUID, vyhraje nejvyšší trojice `(updatedAt, rev, id)`, s lexikografickým porovnáním ID.
Každý poražený dostane tombstone s `rev + 1` a shodným `updatedAt` a `deletedAt`.
Použije se čas sloučení z hodin repozitáře, alespoň však dosavadní `updatedAt + 1 ms`.
Tím se stejná vzdálená volba při dalším importu neoživí ani při rozdílných hodinách zařízení.

## 3. Varianty backendu (po 1.0)

| Varianta | Jak | Poznámka |
|---|---|---|
| WebDAV | soubor `nakupy-sync.json` (nebo adresář change-logů na zařízení) na NASu (Synology WebDAV), Nextcloud apod. | mimo domov potřebuje WireGuard nebo veřejnou službu. Přihlašovací údaje v Android Keystore |
| Adresář (SAF) | soubor ve složce synchronizované Syncthingem nebo jiným nástrojem | aplikace síť vůbec neřeší, konflikty souborů řeší sloučení |
| Nearby / QR | přímá výměna dvou telefonů | jen ad hoc |

Rozhodnutí o variantě je nové D po 1.0.
