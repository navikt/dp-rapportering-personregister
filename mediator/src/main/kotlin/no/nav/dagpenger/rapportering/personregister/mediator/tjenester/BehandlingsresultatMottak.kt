package no.nav.dagpenger.rapportering.personregister.mediator.tjenester

import com.github.navikt.tbd_libs.rapids_and_rivers.JsonMessage
import com.github.navikt.tbd_libs.rapids_and_rivers.River
import com.github.navikt.tbd_libs.rapids_and_rivers.asLocalDate
import com.github.navikt.tbd_libs.rapids_and_rivers_api.MessageContext
import com.github.navikt.tbd_libs.rapids_and_rivers_api.MessageMetadata
import com.github.navikt.tbd_libs.rapids_and_rivers_api.RapidsConnection
import io.github.oshai.kotlinlogging.KotlinLogging
import io.github.oshai.kotlinlogging.withLoggingContext
import io.micrometer.core.instrument.MeterRegistry
import io.opentelemetry.instrumentation.annotations.WithSpan
import no.nav.dagpenger.rapportering.personregister.mediator.FremtidigHendelseMediator
import no.nav.dagpenger.rapportering.personregister.mediator.PersonMediator
import no.nav.dagpenger.rapportering.personregister.mediator.db.MeldingerRepository
import no.nav.dagpenger.rapportering.personregister.mediator.db.PersonRepository
import no.nav.dagpenger.rapportering.personregister.mediator.metrikker.BehandlingsresultatMetrikker
import no.nav.dagpenger.rapportering.personregister.mediator.utils.UUIDv7
import no.nav.dagpenger.rapportering.personregister.mediator.utils.validerIdent
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.VedtakHendelse
import no.nav.dagpenger.rapportering.personregister.modell.utils.erIFortidEllerIdag
import no.nav.dagpenger.rapportering.personregister.modell.utils.erIdagEllerIFremtid
import java.time.LocalDate
import java.time.LocalDateTime.now

private val logger = KotlinLogging.logger {}
private val sikkerlogg = KotlinLogging.logger("tjenestekall")

private const val OPPRINNELSE_PÅ_RETTIGHETSPERIODER_SOM_ER_BEHANDLET_TIDLIGERE = "Arvet"

class BehandlingsresultatMottak(
    rapidsConnection: RapidsConnection,
    private val personRepository: PersonRepository,
    private val personMediator: PersonMediator,
    private val fremtidigHendelseMediator: FremtidigHendelseMediator,
    private val behandlingsresultatMetrikker: BehandlingsresultatMetrikker,
    private val meldingerRepository: MeldingerRepository,
) : River.PacketListener {
    init {
        River(rapidsConnection)
            .apply {
                precondition {
                    it.requireValue("@event_name", "behandlingsresultat")
                }
                validate {
                    it.requireKey(
                        "@id",
                        "behandletHendelse",
                        "behandlingId",
                        "behandlingskjedeId",
                        "ident",
                        "automatisk",
                        "rettighetsperioder",
                    )
                }
                validate { it.forbidValue("regelverk", "Ferietillegg") }
            }.register(this)
    }

    @WithSpan
    override fun onPacket(
        packet: JsonMessage,
        context: MessageContext,
        metadata: MessageMetadata,
        meterRegistry: MeterRegistry,
    ) {
        val korrelasjonsId = UUIDv7.fromString(packet["@id"].asString())
        val behandlingId = packet["behandlingId"].asString()
        val behandlingskjedeId = packet["behandlingskjedeId"].asString()
        val rettighetsperioder = packet["rettighetsperioder"]
        val ident = packet["ident"].asString()

        withLoggingContext(
            "behandlingId" to behandlingId,
            "behandlingskjedeId" to behandlingskjedeId,
            "event_name" to "behandlingsresultat",
        ) {
            logger.info { "Mottok behandlingsresultat-melding" }
            sikkerlogg.info {
                "Mottok behandlingsresultat-melding, ident=$ident (melding logges på neste linje. Er den ikke der? Se https://nav-it.slack.com/docs/T5LNAMWNA/F0B9N9UB7S5)"
            }
            sikkerlogg.info { "Mottok behandlingsresultat-melding, ident=$ident: ${packet.toJson()}" }
            behandlingsresultatMetrikker.behandlingsresultatMottatt.increment()

            try {
                ident.validerIdent()

                meldingerRepository.lagreInnkommendeMelding(
                    korrelasjonsId = korrelasjonsId,
                    ident = ident,
                    relevantMeldingsinnhold =
                        """
                        {
                            "@event_name": "${packet["@event_name"].asString()}",
                            "behandlingId": "$behandlingId",
                            "behandlingskjedeId": "$behandlingskjedeId",
                            "rettighetsperioder": [ ${rettighetsperioder.toList().joinToString(",") { it.toString() }} ]
                        }
                        """.trimIndent(),
                )

                personRepository.slettFremtidigeVedtakHendelser(ident, behandlingskjedeId)

                rettighetsperioder
                    .toList()
                    .sortedBy { it["fraOgMed"].asLocalDate() }
                    .forEachIndexed { index, rettighetsperiode ->
                        val opprinnelse = rettighetsperiode["opprinnelse"].asString()
                        val fraOgMed = rettighetsperiode["fraOgMed"].asLocalDate()
                        val tilOgMed = rettighetsperiode["tilOgMed"]?.asLocalDate()
                        val harRett = rettighetsperiode["harRett"].asBoolean()
                        var behandlet = false

                        if (rettighetsperiodenSkalBehandlesNå(opprinnelse, fraOgMed)) {
                            logger.info {
                                "Rettighetsperiode behandles nå: fraOgMed=$fraOgMed, tilOgMed=$tilOgMed, harRett=$harRett"
                            }
                            sikkerlogg.info {
                                "Rettighetsperiode behandles nå: fraOgMed=$fraOgMed, tilOgMed=$tilOgMed, harRett=$harRett, ident=$ident"
                            }

                            val vedtakHendelse =
                                VedtakHendelse(
                                    korrelasjonsId = korrelasjonsId,
                                    ident = ident,
                                    motattTidspunkt = now(),
                                    startTidspunkt = fraOgMed.atStartOfDay(),
                                    sluttTidspunkt = tilOgMed?.atStartOfDay(),
                                    referanseId = "$behandlingId-$index",
                                    utfall = harRett,
                                    behandlingskjedeId = behandlingskjedeId,
                                )
                            personMediator.behandle(vedtakHendelse)
                            behandlet = true
                        }

                        if (rettighetsperiodenSkalBehandlesSomFremtidigStart(fraOgMed)) {
                            logger.info {
                                "Rettighetsperiode med fremtidig start legges inn i fremtidig_hendelse: fraOgMed=$fraOgMed, tilOgMed=$tilOgMed, harRett=$harRett"
                            }
                            sikkerlogg.info {
                                "Rettighetsperiode med fremtidig start legges inn i fremtidig_hendelse: fraOgMed=$fraOgMed, tilOgMed=$tilOgMed, harRett=$harRett, ident=$ident"
                            }

                            fremtidigHendelseMediator.behandle(
                                VedtakHendelse.medFremtidigStart(
                                    korrelasjonsId = korrelasjonsId,
                                    ident = ident,
                                    startTidspunkt = fraOgMed.atStartOfDay(),
                                    sluttTidspunkt = tilOgMed?.atStartOfDay(),
                                    referanseId = "$behandlingId-$index",
                                    utfall = harRett,
                                    behandlingskjedeId = behandlingskjedeId,
                                ),
                            )
                            behandlet = true
                        }

                        if (tilOgMed != null && rettighetsperiodenSkalBehandlesSomFremtidigStans(tilOgMed)) {
                            logger.info {
                                "Rettighetsperiode med fremtidig stans legges inn i fremtidig_hendelse: fraOgMed=$fraOgMed, tilOgMed=$tilOgMed, harRett=$harRett"
                            }
                            sikkerlogg.info {
                                "Rettighetsperiode med fremtidig stans legges inn i fremtidig_hendelse: fraOgMed=$fraOgMed, tilOgMed=$tilOgMed, harRett=$harRett, ident=$ident"
                            }

                            fremtidigHendelseMediator.behandle(
                                VedtakHendelse.medFremtidigStans(
                                    korrelasjonsId = korrelasjonsId,
                                    ident = ident,
                                    startTidspunkt = fraOgMed.atStartOfDay(),
                                    sluttTidspunkt = tilOgMed.atStartOfDay(),
                                    referanseId = "$behandlingId-$index",
                                    utfall = harRett,
                                    behandlingskjedeId = behandlingskjedeId,
                                ),
                            )
                            behandlet = true
                        }

                        if (!behandlet && opprinnelse != OPPRINNELSE_PÅ_RETTIGHETSPERIODER_SOM_ER_BEHANDLET_TIDLIGERE) {
                            logger.error {
                                "Rettighetsperiode behandles ikke: fraOgMed=$fraOgMed, tilOgMed=$tilOgMed, harRett=$harRett"
                            }
                            sikkerlogg.error {
                                "Rettighetsperiode behandles ikke: fraOgMed=$fraOgMed, tilOgMed=$tilOgMed, harRett=$harRett, ident=$ident"
                            }
                        }
                    }
            } catch (e: Exception) {
                logger.error(e) { "Feil ved behandling av behandlingsresultat" }
                sikkerlogg.error(e) { "Feil ved behandling av behandlingsresultat, ident=$ident. Selve meldingen er logget tidligere." }
                behandlingsresultatMetrikker.behandlingsresultatFeilet.increment()
                throw e
            }
        }
    }

    private fun rettighetsperiodenSkalBehandlesNå(
        opprinnelse: String,
        fraOgMed: LocalDate,
    ): Boolean = opprinnelse != OPPRINNELSE_PÅ_RETTIGHETSPERIODER_SOM_ER_BEHANDLET_TIDLIGERE && fraOgMed.erIFortidEllerIdag()

    private fun rettighetsperiodenSkalBehandlesSomFremtidigStart(fraOgMed: LocalDate): Boolean = !fraOgMed.erIFortidEllerIdag()

    private fun rettighetsperiodenSkalBehandlesSomFremtidigStans(tilOgMed: LocalDate): Boolean = tilOgMed.erIdagEllerIFremtid()
}
