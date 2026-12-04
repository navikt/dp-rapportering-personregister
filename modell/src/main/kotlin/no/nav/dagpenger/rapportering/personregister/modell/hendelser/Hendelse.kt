package no.nav.dagpenger.rapportering.personregister.modell.hendelser

import no.nav.dagpenger.rapportering.personregister.modell.Kildesystem
import no.nav.dagpenger.rapportering.personregister.modell.Person
import java.time.LocalDateTime
import java.util.UUID

interface Hendelse {
    val korrelasjonsId: UUID
    val ident: String
    val motattTidspunkt: LocalDateTime
    val startTidspunkt: LocalDateTime
    val sluttTidspunkt: LocalDateTime?
    val kilde: Kildesystem
    val referanseId: String

    fun behandle(person: Person) {}
}
