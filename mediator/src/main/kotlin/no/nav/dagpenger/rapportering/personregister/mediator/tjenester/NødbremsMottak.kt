package no.nav.dagpenger.rapportering.personregister.mediator.tjenester

import com.github.navikt.tbd_libs.rapids_and_rivers.JsonMessage
import com.github.navikt.tbd_libs.rapids_and_rivers.River
import com.github.navikt.tbd_libs.rapids_and_rivers_api.MessageContext
import com.github.navikt.tbd_libs.rapids_and_rivers_api.MessageMetadata
import com.github.navikt.tbd_libs.rapids_and_rivers_api.RapidsConnection
import io.github.oshai.kotlinlogging.KotlinLogging
import io.micrometer.core.instrument.MeterRegistry
import io.opentelemetry.instrumentation.annotations.WithSpan
import no.nav.dagpenger.rapportering.personregister.mediator.PersonMediator
import no.nav.dagpenger.rapportering.personregister.mediator.db.MeldingerRepository
import no.nav.dagpenger.rapportering.personregister.mediator.utils.UUIDv7
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.NødbremsHendelse
import java.time.LocalDateTime

private val logger = KotlinLogging.logger {}
private val sikkerLogg = KotlinLogging.logger("tjenestekall")

class NødbremsMottak(
    val rapidsConnection: RapidsConnection,
    private val personMediator: PersonMediator,
    private val meldingerRepository: MeldingerRepository,
) : River.PacketListener {
    init {
        River(rapidsConnection)
            .apply {
                precondition { it.requireValue("@event_name", "ramps_nødbrems") }
                validate {
                    it.requireKey("@id", "ident")
                }
            }.register(this)
    }

    @WithSpan
    override fun onPacket(
        packet: JsonMessage,
        context: MessageContext,
        metadata: MessageMetadata,
        meterRegistry: MeterRegistry,
    ) {
        val ident = packet["ident"].asString()

        logger.info { "Mottok melding om at nødbrems aktiveres" }
        sikkerLogg.info { "Mottok melding om at nødbrems aktiveres for $ident" }

        try {
            val korrelasjonsId = UUIDv7.fromString(packet["@id"].asString())

            val relevantMeldingsinnhold =
                """
                {
                    "@event_name": "${packet["@event_name"].asString()}"
                }
                """.trimIndent()

            meldingerRepository.lagreInnkommendeMelding(
                korrelasjonsId = korrelasjonsId,
                ident = ident,
                relevantMeldingsinnhold = relevantMeldingsinnhold,
            )

            personMediator.behandle(
                NødbremsHendelse(
                    korrelasjonsId = korrelasjonsId,
                    ident = ident,
                    motattTidspunkt = LocalDateTime.now(),
                    startTidspunkt = LocalDateTime.now(),
                    referanseId = UUIDv7.newUuid().toString(),
                ),
            )
        } catch (e: Exception) {
            logger.error(e) { "Feil ved behandling av nødbrems" }
            sikkerLogg.error(e) { "Feil ved behandling av nødbrems: ${packet.toJson()}" }
            throw e
        }
    }
}
