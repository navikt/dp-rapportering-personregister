package no.nav.dagpenger.rapportering.personregister.modell.hendelser

import io.github.oshai.kotlinlogging.KotlinLogging
import no.nav.dagpenger.rapportering.personregister.modell.AnsvarligSystem
import no.nav.dagpenger.rapportering.personregister.modell.Arbeidssøkerperiode
import no.nav.dagpenger.rapportering.personregister.modell.Person
import no.nav.dagpenger.rapportering.personregister.modell.erArbeidssøker
import no.nav.dagpenger.rapportering.personregister.modell.gjeldende
import no.nav.dagpenger.rapportering.personregister.modell.leggTilNyArbeidssøkerperiode
import no.nav.dagpenger.rapportering.personregister.modell.overtattBekreftelse
import no.nav.dagpenger.rapportering.personregister.modell.sendOvertakelsesmelding
import no.nav.dagpenger.rapportering.personregister.modell.sendStartMeldingTilMeldekortregister
import no.nav.dagpenger.rapportering.personregister.modell.vurderNyStatus
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

private val logger = KotlinLogging.logger {}
private val sikkerLogg = KotlinLogging.logger("tjenestekall")

data class StartetArbeidssøkerperiodeHendelse(
    override val korrelasjonsId: UUID,
    override val periodeId: UUID,
    override val ident: String,
    override val motattTidspunkt: LocalDateTime = LocalDateTime.now(),
    override val startTidspunkt: LocalDateTime,
    val arbeidssøkerperioder: List<Arbeidssøkerperiode> = emptyList(),
) : ArbeidssøkerperiodeHendelse(periodeId) {
    override val sluttTidspunkt = null

    override fun behandle(person: Person) {
        logger.info { "Starter behandling av arbeidssøkerperiodeHendelse, periodeId=$periodeId, korrelasjonsId=$korrelasjonsId" }
        person.hendelser.add(this)

        oppdaterGjeldendeperiode(person, this)
        settDpRettOgSendStartmelding(person, korrelasjonsId)

        person
            .vurderNyStatus()
            .takeIf { it != person.status }
            ?.also { person.setStatus(it) }
            ?.takeIf { !person.overtattBekreftelse }
            ?.also { person.sendOvertakelsesmelding(korrelasjonsId) }

        logger.info { "Fullført behandling av arbeidssøkerperiodeHendelse, periodeId=$periodeId, korrelasjonsId=$korrelasjonsId" }
    }
}

private fun settDpRettOgSendStartmelding(
    person: Person,
    korrelasjonsId: UUID,
) {
    if (person.ansvarligSystem == AnsvarligSystem.DP && person.erArbeidssøker && !person.harRettTilDp) {
        val nyesteSøknad = person.hendelser.filterIsInstance<SøknadHendelse>().maxByOrNull { it.startTidspunkt }

        if (nyesteSøknad == null) {
            val melding =
                "Mangler søknad for bruker som har registrert seg som arbeidssøker, dette burde ikke skje og må undersøkes. " +
                    "Setter ikke harRettTilDp og starter ikke meldekortproduksjon." +
                    "periodeId=${person.arbeidssøkerperioder.gjeldende?.periodeId}, korrelasjonsId=$korrelasjonsId"
            logger.error { melding }
            sikkerLogg.error { "$melding, ident=${person.ident}" }
            return
        }

        if (person.harVedtakSomGjelderPåEllerEtter(nyesteSøknad.startTidspunkt.toLocalDate())) {
            logger.info {
                "Det finnes et vedtak som gjelder på eller etter brukerens nyeste søknad. " +
                    "Søknaden antas å være ferdigbehandlet tidligere og brukeren har ingen aktiv søknad.  " +
                    "Setter ikke harRettTilDp og starter ikke meldekortproduksjon." +
                    "periodeId=${person.arbeidssøkerperioder.gjeldende?.periodeId}, korrelasjonsId=$korrelasjonsId"
            }
            return
        }

        logger.info {
            "Person som eier periodeId=${person.arbeidssøkerperioder.gjeldende?.periodeId} har registrert seg " +
                "som arbeidssøker etter innsending av søknad og før vedtak i DP-Sak. Starter derfor meldekortproduksjon, " +
                "korrelasjonsId=$korrelasjonsId"
        }

        person.setHarRettTilDp(true)
        person.sendStartMeldingTilMeldekortregister(
            fraOgMed = nyesteSøknad.startTidspunkt,
            korrelasjonsId = korrelasjonsId,
        )
    }
}

private fun Person.harVedtakSomGjelderPåEllerEtter(søknadStartDato: LocalDate): Boolean =
    hendelser.filterIsInstance<VedtakHendelse>().any { vedtak ->
        val vedtakStartDato = vedtak.startTidspunkt.toLocalDate()
        val vedtakSluttDato = vedtak.sluttTidspunkt?.toLocalDate()

        val gjelderPåSøknadsdato =
            !vedtakStartDato.isAfter(søknadStartDato) &&
                (vedtakSluttDato == null || !vedtakSluttDato.isBefore(søknadStartDato))
        val heleVedtaketErEtterSøknadsdato = !vedtakStartDato.isBefore(søknadStartDato)

        gjelderPåSøknadsdato || heleVedtaketErEtterSøknadsdato
    }

private fun oppdaterGjeldendeperiode(
    person: Person,
    hendelse: StartetArbeidssøkerperiodeHendelse,
) {
    if (person.arbeidssøkerperioder.none { it.periodeId == hendelse.periodeId }) {
        person.arbeidssøkerperioder.gjeldende?.apply {
            val melding =
                "Personen har allerede en aktiv arbeidssøkerperiode. Avslutter den før vi starter en ny. " +
                    "periodeId=$periodeId, korrelasjonsId=${hendelse.korrelasjonsId}"
            logger.warn { melding }
            sikkerLogg.warn { "$melding, ident=${person.ident}" }
            sluttTidspunkt =
                hendelse.arbeidssøkerperioder.firstOrNull { periode -> periode.periodeId == this.periodeId }?.sluttTidspunkt
                    ?: LocalDateTime.now()
            overtattBekreftelse = false
        }

        person.leggTilNyArbeidssøkerperiode(hendelse)
    }
}
