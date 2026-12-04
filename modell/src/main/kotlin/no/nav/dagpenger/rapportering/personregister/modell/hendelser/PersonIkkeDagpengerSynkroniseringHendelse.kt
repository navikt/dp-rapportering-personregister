package no.nav.dagpenger.rapportering.personregister.modell.hendelser

import no.nav.dagpenger.rapportering.personregister.modell.Kildesystem
import no.nav.dagpenger.rapportering.personregister.modell.Kildesystem.Dagpenger
import no.nav.dagpenger.rapportering.personregister.modell.Person
import java.time.LocalDateTime
import java.time.LocalDateTime.now
import java.util.UUID

data class PersonIkkeDagpengerSynkroniseringHendelse(
    override val korrelasjonsId: UUID,
    override val ident: String,
    override val motattTidspunkt: LocalDateTime = now(),
    override val referanseId: String,
    override val startTidspunkt: LocalDateTime,
    val dagpengerbruker: Boolean = true,
) : Hendelse {
    override val sluttTidspunkt = null
    override val kilde: Kildesystem = Dagpenger

    override fun behandle(person: Person) {
        person.hendelser.add(this)
        person.setMeldeplikt(false)
        person.setMeldegruppe(null)
    }
}
