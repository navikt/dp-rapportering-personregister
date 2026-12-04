package no.nav.dagpenger.rapportering.personregister.modell.hendelser

import io.github.oshai.kotlinlogging.KotlinLogging
import no.nav.dagpenger.rapportering.personregister.modell.Kildesystem
import no.nav.dagpenger.rapportering.personregister.modell.Person
import no.nav.dagpenger.rapportering.personregister.modell.gjeldende
import no.nav.dagpenger.rapportering.personregister.modell.oppfyllerKrav
import no.nav.dagpenger.rapportering.personregister.modell.sendFrasigelsesmelding
import no.nav.dagpenger.rapportering.personregister.modell.sendOvertakelsesmelding
import no.nav.dagpenger.rapportering.personregister.modell.utils.erIFortid
import no.nav.dagpenger.rapportering.personregister.modell.vurderNyStatus
import java.time.LocalDateTime
import java.time.LocalDateTime.now
import java.util.UUID

private val logger = KotlinLogging.logger {}

data class MeldepliktHendelse(
    override val korrelasjonsId: UUID,
    override val ident: String,
    override val motattTidspunkt: LocalDateTime = now(),
    override val referanseId: String,
    override val startTidspunkt: LocalDateTime,
    override val sluttTidspunkt: LocalDateTime?,
    val statusMeldeplikt: Boolean,
    val harMeldtSeg: Boolean,
    override val kilde: Kildesystem = Kildesystem.Arena,
) : Hendelse {
    override fun behandle(person: Person) {
        if (this.gjelderTilbakeITid(person)) {
            logger.warn { "MeldepliktHendelse med referanseId $referanseId gjelder tilbake i tid. Ignorerer." }
            person.hendelser.add(this)
            return
        }

        person.hendelser.add(this)
        person.setMeldeplikt(statusMeldeplikt)

        person
            .vurderNyStatus()
            .takeIf { it != person.status }
            ?.let {
                person.setStatus(it)
                if (person.oppfyllerKrav) {
                    person.sendOvertakelsesmelding(korrelasjonsId)
                } else {
                    person.arbeidssøkerperioder.gjeldende
                        ?.let { periode -> person.sendFrasigelsesmelding(periode.periodeId, !harMeldtSeg, korrelasjonsId) }
                }
            }
    }
}

private fun MeldepliktHendelse.gjelderTilbakeITid(person: Person) =
    person.hendelser
        .filterIsInstance<MeldepliktHendelse>()
        .maxByOrNull { it.startTidspunkt }
        ?.let { sisteMeldepliktHendelse ->
            this.startTidspunkt.isBefore(sisteMeldepliktHendelse.startTidspunkt) &&
                this.sluttTidspunkt?.erIFortid() == true
        } ?: false
