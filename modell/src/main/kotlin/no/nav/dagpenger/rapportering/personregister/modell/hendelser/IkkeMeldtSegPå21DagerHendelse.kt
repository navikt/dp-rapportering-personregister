package no.nav.dagpenger.rapportering.personregister.modell.hendelser

import no.nav.dagpenger.rapportering.personregister.modell.Arbeidssøkerperiode
import no.nav.dagpenger.rapportering.personregister.modell.Kildesystem
import no.nav.dagpenger.rapportering.personregister.modell.Person
import no.nav.dagpenger.rapportering.personregister.modell.gjeldende
import no.nav.dagpenger.rapportering.personregister.modell.sendFrasigelsesmelding
import java.time.LocalDateTime
import java.time.LocalDateTime.now
import java.util.UUID

class IkkeMeldtSegPå21DagerHendelse(
    override val korrelasjonsId: UUID,
    override val ident: String,
    override val motattTidspunkt: LocalDateTime = now(),
    override val startTidspunkt: LocalDateTime,
    override val referanseId: String,
) : Hendelse {
    override val sluttTidspunkt = null

    override fun behandle(person: Person) {
        person.hendelser.add(this)

        person.arbeidssøkerperioder.gjeldende
            ?.also { periode ->
                periode.årsakTilUtmelding = Arbeidssøkerperiode.ÅrsakTilUtmelding.IKKE_MELDT_SEG_PÅ_21_DAGER
                person.sendFrasigelsesmelding(periode.periodeId, true, korrelasjonsId)
            }
    }

    override val kilde: Kildesystem = Kildesystem.Meldekortregister
}
