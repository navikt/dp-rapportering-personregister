package no.nav.dagpenger.rapportering.personregister.mediator.service

import com.github.navikt.tbd_libs.rapids_and_rivers.JsonMessage
import com.github.navikt.tbd_libs.rapids_and_rivers_api.RapidsConnection
import io.github.oshai.kotlinlogging.KotlinLogging
import no.nav.dagpenger.rapportering.personregister.mediator.ZONE_ID
import no.nav.dagpenger.rapportering.personregister.mediator.connector.ArbeidssøkerConnector
import no.nav.dagpenger.rapportering.personregister.mediator.connector.MeldekortregisterConnector
import no.nav.dagpenger.rapportering.personregister.mediator.db.ArbeidssøkerperiodeUtmeldingInfo
import no.nav.dagpenger.rapportering.personregister.mediator.db.MeldingerRepository
import no.nav.dagpenger.rapportering.personregister.mediator.db.PersonRepository
import no.nav.dagpenger.rapportering.personregister.mediator.metrikker.AvsluttetArbeidssøkerperiodeMetrikker
import no.nav.dagpenger.rapportering.personregister.modell.AnsvarligSystem
import no.nav.dagpenger.rapportering.personregister.modell.Arbeidssøkerperiode
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

class ArbeidssøkerService(
    private val personRepository: PersonRepository,
    private val arbeidssøkerConnector: ArbeidssøkerConnector,
    private val meldekortregisterConnector: MeldekortregisterConnector,
    private val rapidsConnection: () -> RapidsConnection,
    private val avsluttetArbeidssøkerperiodeMetrikker: AvsluttetArbeidssøkerperiodeMetrikker,
    private val meldingerRepository: MeldingerRepository,
) {
    suspend fun hentSisteArbeidssøkerperiode(ident: String): Arbeidssøkerperiode? = hentArbeidssøkerperioder(ident).firstOrNull()

    suspend fun hentArbeidssøkerperioder(ident: String): List<Arbeidssøkerperiode> =
        arbeidssøkerConnector.hentArbeidssøkerperioder(ident).map {
            Arbeidssøkerperiode(
                periodeId = it.periodeId,
                startTidspunkt =
                    it.startet
                        .atZoneSameInstant(ZONE_ID)
                        .toLocalDateTime(),
                sluttTidspunkt =
                    it.avsluttet
                        ?.atZoneSameInstant(ZONE_ID)
                        ?.toLocalDateTime(),
                ident = ident,
                overtattBekreftelse = null,
                sisteBekreftelsestidspunkt =
                    it.hendelser
                        .filter { it.type == "BEKREFTELSE_V1" }
                        .maxOfOrNull { hendelse ->
                            hendelse.tidspunkt
                        }?.atZoneSameInstant(ZONE_ID)
                        ?.toLocalDateTime(),
            )
        }

    suspend fun publiserAvsluttetArbeidssøkerperiode(
        ident: String,
        periodeId: UUID,
        korrelasjonsId: UUID,
    ) {
        personRepository.hentPerson(ident)?.let { person ->
            if (person.ansvarligSystem == AnsvarligSystem.DP) {
                logger.info {
                    "Bruker har ansvarligSystem == DP, publiserer avsluttet arbeidssøkerperiode for periodeId $periodeId"
                }
                val periode =
                    hentArbeidssøkerperioder(ident).firstOrNull { it.periodeId == periodeId }
                        ?: run {
                            logger.error {
                                "Kunne ikke publisere melding om avsluttet arbeidssøkerperiode. Fant ikke arbeidssøkerperiode med periodeId $periodeId"
                            }
                            sikkerLogg.error {
                                "Kunne ikke publisere melding om avsluttet arbeidssøkerperiode. Fant ikke arbeidssøkerperiode med periodeId $periodeId, ident=$ident"
                            }
                            return
                        }
                val avregistrertTidspunkt = periode.hentAvregistrertTidspunkt()
                val utmeldinginfo = hentEllerOpprettUtmeldinginfo(periodeId, ident)
                val fastsattMeldedato =
                    hentFastsattMeldedato(
                        periode.ident,
                        periodeId,
                        utmeldinginfo.årsakTilUtmelding,
                        utmeldinginfo.datoForUtmelding,
                    )

                val melding =
                    avsluttetMelding(
                        periode = periode,
                        fastsattMeldedato = fastsattMeldedato,
                        avregistrertTidspunkt = avregistrertTidspunkt,
                        årsak = utmeldinginfo.årsakTilUtmelding,
                    )

                publiser(periode, melding, korrelasjonsId)
            } else {
                logger.info {
                    "Bruker har ansvarligSystem != DP, publiserer ikke avsluttet arbeidssøkerperiode for periodeId $periodeId"
                }
            }
        }
    }

    private fun Arbeidssøkerperiode.hentAvregistrertTidspunkt(): LocalDateTime =
        sluttTidspunkt ?: throw IllegalArgumentException(
            "Periode $periodeId er ikke avsluttet og kan ikke publiseres",
        )

    private fun publiser(
        periode: Arbeidssøkerperiode,
        melding: JsonMessage,
        korrelasjonsId: UUID,
    ) {
        try {
            rapidsConnection().publish(periode.ident, melding.toJson())

            meldingerRepository.lagreUtgåendeMelding(
                korrelasjonsId = korrelasjonsId,
                ident = periode.ident,
                melding = melding.toJson(),
            )

            avsluttetArbeidssøkerperiodeMetrikker.avsluttetArbeidssøkerperiodeSendt.increment()
            logger.info { "Publiserte avsluttet_arbeidssokerperiode for periodeId ${periode.periodeId}" }
        } catch (e: Exception) {
            avsluttetArbeidssøkerperiodeMetrikker.avsluttetArbeidssøkerperiodeUtsendingFeilet.increment()
            logger.error(e) { "Feil ved publisering, periodeId=${periode.periodeId}" }
            sikkerLogg.error(e) { "Feil ved publisering, periodeId=${periode.periodeId}, ident=${periode.ident}" }
            throw e
        }
    }

    private fun hentEllerOpprettUtmeldinginfo(
        periodeId: UUID,
        ident: String,
    ): ArbeidssøkerperiodeUtmeldingInfo =
        personRepository.hentUtmeldinginfo(periodeId, ident)
            ?: ArbeidssøkerperiodeUtmeldingInfo(
                årsakTilUtmelding = Arbeidssøkerperiode.ÅrsakTilUtmelding.UTMELDT_I_ARBEIDSSØKERREGISTERET,
                datoForUtmelding = LocalDate.now(),
            ).also { utmeldinginfo ->
                logger.info {
                    "Ingen årsak til utmelding lagret for periodeId=$periodeId. Lagrer UTMELDT_I_ARBEIDSSØKERREGISTERET som årsak."
                }
                sikkerLogg.info {
                    "Ingen årsak til utmelding lagret for periodeId=$periodeId, ident=$ident. Lagrer UTMELDT_I_ARBEIDSSØKERREGISTERET som årsak."
                }
                personRepository.lagreÅrsakTilUtmelding(periodeId, ident, utmeldinginfo.årsakTilUtmelding)
            }

    private suspend fun hentFastsattMeldedato(
        ident: String,
        periodeId: UUID,
        årsakTilUtmelding: Arbeidssøkerperiode.ÅrsakTilUtmelding,
        datoForUtmelding: LocalDate,
    ): LocalDate? {
        val fastsatt =
            meldekortregisterConnector.hentSisteFastsattMeldedato(
                ident,
                årsakTilUtmelding,
                datoForUtmelding,
            )
        logger.info { "fastsattMeldedato=$fastsatt for periodeId=$periodeId" }
        return fastsatt
    }

    private fun avsluttetMelding(
        periode: Arbeidssøkerperiode,
        fastsattMeldedato: LocalDate?,
        avregistrertTidspunkt: LocalDateTime,
        årsak: Arbeidssøkerperiode.ÅrsakTilUtmelding,
    ): JsonMessage =
        JsonMessage.newMessage(
            "avsluttet_arbeidssokerperiode",
            buildMap {
                put("ident", periode.ident)
                put("periodeId", periode.periodeId)
                put("avregistrertTidspunkt", avregistrertTidspunkt)
                put("årsak", årsak.dbValue)
                fastsattMeldedato?.let { put("fastsattMeldedato", it) }
            },
        )

    companion object {
        private val logger = KotlinLogging.logger {}
        private val sikkerLogg = KotlinLogging.logger("tjenestekall")
    }
}
