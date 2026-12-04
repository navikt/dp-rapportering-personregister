package no.nav.dagpenger.rapportering.personregister.modell.helper

import no.nav.dagpenger.rapportering.personregister.modell.Arbeidssøkerperiode
import no.nav.dagpenger.rapportering.personregister.modell.Person
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.AnnenMeldegruppeHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.AvsluttetArbeidssøkerperiodeHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.DagpengerMeldegruppeHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.MeldepliktHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.StartetArbeidssøkerperiodeHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.SøknadHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.VedtakHendelse
import java.time.LocalDateTime
import java.util.UUID

val ident = "12345678901"
val nå: LocalDateTime = LocalDateTime.now()
val tidligere: LocalDateTime = nå.minusDays(1)
val periodeId: UUID = UUID.randomUUID()

fun testPerson(block: Person.() -> Unit) {
    Person(ident).apply(block)
}

fun arbeidssøker(
    overtattBekreftelse: Boolean = false,
    block: Person.() -> Unit,
) {
    Person(ident)
        .apply {
            arbeidssøkerperioder.add(
                Arbeidssøkerperiode(
                    periodeId,
                    ident,
                    LocalDateTime.now(),
                    null,
                    overtattBekreftelse = overtattBekreftelse,
                ),
            )
        }.apply(block)
}

fun dagpengerMeldegruppeHendelse(
    dato: LocalDateTime = nå,
    startTidspunkt: LocalDateTime = nå,
    sluttTidspunkt: LocalDateTime? = null,
    referanseId: String = "123",
    korrelasjonsId: UUID = UUID.randomUUID(),
) = DagpengerMeldegruppeHendelse(korrelasjonsId, ident, dato, referanseId, startTidspunkt, sluttTidspunkt, "DAGP", true)

fun annenMeldegruppeHendelse(
    dato: LocalDateTime = nå,
    startTidspunkt: LocalDateTime = nå,
    sluttTidspunkt: LocalDateTime? = null,
    referanseId: String = "123",
    korrelasjonsId: UUID = UUID.randomUUID(),
) = AnnenMeldegruppeHendelse(korrelasjonsId, ident, dato, referanseId, startTidspunkt, sluttTidspunkt, "ARBS", true)

fun meldepliktHendelse(
    dato: LocalDateTime = nå,
    startTidspunkt: LocalDateTime = nå,
    sluttTidspunkt: LocalDateTime? = null,
    status: Boolean = false,
    korrelasjonsId: UUID = UUID.randomUUID(),
) = MeldepliktHendelse(korrelasjonsId, ident, dato, "123", startTidspunkt, sluttTidspunkt, status, true)

fun startetArbeidssøkerperiodeHendelse(
    periodeId: UUID = UUID.randomUUID(),
    ident: String = "12345678901",
    startTidspunkt: LocalDateTime = tidligere,
    korrelasjonsId: UUID = UUID.randomUUID(),
    arbeidssøkerperioder: List<Arbeidssøkerperiode> = emptyList(),
) = StartetArbeidssøkerperiodeHendelse(korrelasjonsId, periodeId, ident, nå, startTidspunkt, arbeidssøkerperioder)

fun avsluttetArbeidssøkerperiodeHendelse(
    periodeId: UUID = UUID.randomUUID(),
    ident: String = "12345678901",
    startTidspunkt: LocalDateTime = tidligere,
    sluttTidspunkt: LocalDateTime = nå,
    korrelasjonsId: UUID = UUID.randomUUID(),
) = AvsluttetArbeidssøkerperiodeHendelse(korrelasjonsId, periodeId, ident, startTidspunkt, sluttTidspunkt, nå)

fun vedtakHendelse(
    dato: LocalDateTime = nå,
    startTidspunkt: LocalDateTime,
    sluttTidspunkt: LocalDateTime?,
    referanseId: String = "vedtak-123",
    utfall: Boolean = true,
    korrelasjonsId: UUID = UUID.randomUUID(),
) = VedtakHendelse(
    korrelasjonsId = korrelasjonsId,
    ident = ident,
    motattTidspunkt = dato,
    startTidspunkt = startTidspunkt,
    referanseId = referanseId,
    sluttTidspunkt = sluttTidspunkt,
    utfall = utfall,
    behandlingskjedeId = null,
)

fun vedtakHendelseMedFremtidigStans(
    dato: LocalDateTime = nå,
    startTidspunkt: LocalDateTime,
    sluttTidspunkt: LocalDateTime,
    referanseId: String = "vedtak-123",
    utfall: Boolean = true,
    korrelasjonsId: UUID = UUID.randomUUID(),
) = VedtakHendelse.medFremtidigStans(
    korrelasjonsId = korrelasjonsId,
    ident = ident,
    tidspunkt = dato,
    startTidspunkt = startTidspunkt,
    referanseId = referanseId,
    sluttTidspunkt = sluttTidspunkt,
    utfall = utfall,
    behandlingskjedeId = null,
)

fun søknadHendelse(
    dato: LocalDateTime = nå,
    startTidspunkt: LocalDateTime = nå,
    referanseId: String = UUID.randomUUID().toString(),
    korrelasjonsId: UUID = UUID.randomUUID(),
) = SøknadHendelse(
    korrelasjonsId = korrelasjonsId,
    ident = ident,
    motattTidspunkt = dato,
    startTidspunkt = startTidspunkt,
    referanseId = referanseId,
)
