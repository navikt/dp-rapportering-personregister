package no.nav.dagpenger.rapportering.personregister.modell.hendelser

import no.nav.dagpenger.rapportering.personregister.modell.AnsvarligSystem
import no.nav.dagpenger.rapportering.personregister.modell.Kildesystem
import no.nav.dagpenger.rapportering.personregister.modell.Person
import no.nav.dagpenger.rapportering.personregister.modell.sendStoppMeldingTilMeldekortregister
import java.time.LocalDateTime
import java.time.LocalDateTime.now
import java.util.UUID

data class NødbremsHendelse(
    override val korrelasjonsId: UUID,
    override val ident: String,
    override val motattTidspunkt: LocalDateTime = now(),
    override val startTidspunkt: LocalDateTime,
    override val referanseId: String,
    override val kilde: Kildesystem = Kildesystem.Dagpenger,
) : Hendelse {
    override val sluttTidspunkt = null

    override fun behandle(person: Person) {
        person.hendelser.add(this)
        person.setAnsvarligSystem(AnsvarligSystem.ARENA)
        person.setHarRettTilDp(false)

        person.sendStoppMeldingTilMeldekortregister(fraOgMed = startTidspunkt, harRett = false, korrelasjonsId = korrelasjonsId)
    }
}
