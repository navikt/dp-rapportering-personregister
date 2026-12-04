package no.nav.dagpenger.rapportering.personregister.modell

import io.kotest.matchers.shouldBe
import io.mockk.mockk
import io.mockk.verify
import no.nav.dagpenger.rapportering.personregister.modell.AnsvarligSystem.DP
import no.nav.dagpenger.rapportering.personregister.modell.Status.DAGPENGERBRUKER
import no.nav.dagpenger.rapportering.personregister.modell.Status.IKKE_DAGPENGERBRUKER
import no.nav.dagpenger.rapportering.personregister.modell.helper.annenMeldegruppeHendelse
import no.nav.dagpenger.rapportering.personregister.modell.helper.dagpengerMeldegruppeHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.AvsluttetArbeidssøkerperiodeHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.IkkeMeldtSegPå21DagerHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.MeldepliktHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.StartetArbeidssøkerperiodeHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.SøknadHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.VedtakHendelse
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.util.UUID

class PersonTest {
    private val ident = "12345678901"
    private val nå = LocalDateTime.now()
    private val senere = nå.plusDays(1)
    private val tidligere = nå.minusDays(1)
    private val periodeId = UUID.randomUUID()

    private val arbeidssøkerperiodeObserver = mockk<PersonObserver>(relaxed = true)

    @Nested
    inner class SøknadHendelser {
        @Test
        fun `behandler søknad hendelse for bruker som ikke oppfyller kravet`() =
            testPerson {
                behandle(søknadHendelse())

                status shouldBe IKKE_DAGPENGERBRUKER

                arbeidssøkerperioder.gjeldende?.overtattBekreftelse shouldBe null
                arbeidssøkerperiodeObserver skalIkkeHaSendtOvertakelseFor this
            }

        @Test
        fun `behandler søknad hendelse for bruker som oppfyller kravet`() =
            arbeidssøker {
                behandle(meldepliktHendelse(status = true))
                behandle(dagpengerMeldegruppeHendelse())
                behandle(søknadHendelse())

                status shouldBe DAGPENGERBRUKER
                arbeidssøkerperiodeObserver skalHaSendtOvertakelseFor this
            }
    }

    @Nested
    inner class VedtakHendelser {
        @Test
        fun `behandler innvilget vedtak hendelse for arbeidssøker`() =
            arbeidssøker {
                val nå = LocalDateTime.now()
                val søknadId = "456"
                hendelser.add(søknadHendelse(referanseId = søknadId))
                val vedtakHendelse = vedtakHendelse(startTidspunkt = nå, utfall = true)
                behandle(vedtakHendelse)

                ansvarligSystem shouldBe DP
                this skalHaSendtStartMeldingFor Periode(vedtakHendelse.startTidspunkt, vedtakHendelse.sluttTidspunkt)
                arbeidssøkerperiodeObserver skalHaSendtOvertakelseFor this
                this.status shouldBe DAGPENGERBRUKER
            }

        @Test
        fun `behandler avslag vedtak hendelse for arbeidssøker`() =
            arbeidssøker {
                val nå = LocalDateTime.now()
                val søknadId = "456"
                hendelser.add(søknadHendelse(referanseId = søknadId))
                behandle(vedtakHendelse(startTidspunkt = nå, utfall = false))

                ansvarligSystem shouldBe DP
                this skalHaSendtStoppMeldingFor Periode(nå, null, false)
                this.status shouldBe IKKE_DAGPENGERBRUKER
            }

        @Test
        fun `behandler avslag vedtak hendelse for dagpengerbruker`() =
            arbeidssøker(overtattBekreftelse = true) {
                val nå = LocalDateTime.now()
                val søknadId = "456"
                hendelser.add(søknadHendelse(referanseId = søknadId))
                behandle(vedtakHendelse(startTidspunkt = nå, utfall = true))

                val stansVedtak = vedtakHendelse(startTidspunkt = nå, utfall = false)
                behandle(stansVedtak)

                ansvarligSystem shouldBe DP
                this skalHaSendtStoppMeldingFor Periode(stansVedtak.startTidspunkt, stansVedtak.sluttTidspunkt, harRett = false)
                this.status shouldBe IKKE_DAGPENGERBRUKER
                arbeidssøkerperiodeObserver skalHaFrasagtAnsvaretFor this
            }

        @Test
        fun `behandler stans på vedtakhendelse med utfall true for dagpengerbruker`() =
            arbeidssøker(overtattBekreftelse = true) {
                val søknadId = "456"
                hendelser.add(søknadHendelse(referanseId = søknadId))
                val nå = LocalDateTime.now()
                behandle(vedtakHendelse(startTidspunkt = nå, utfall = true))

                val stansVedtak = vedtakHendelse(startTidspunkt = nå.minusDays(2), sluttTidspunkt = nå.minusDays(1), utfall = true)
                behandle(stansVedtak)

                ansvarligSystem shouldBe DP
                this skalHaSendtStoppMeldingFor Periode(stansVedtak.startTidspunkt, stansVedtak.sluttTidspunkt, harRett = true)
                this.status shouldBe IKKE_DAGPENGERBRUKER
                arbeidssøkerperiodeObserver skalHaFrasagtAnsvaretFor this
            }
    }

    @Nested
    inner class DagpengerHendelser {
        @Test
        fun `behandler dagpengermeldegruppe hendelse for bruker som ikke oppfyller kravet`() =
            testPerson {
                behandle(meldepliktHendelse(status = false))
                behandle(dagpengerMeldegruppeHendelse())

                status shouldBe IKKE_DAGPENGERBRUKER
                arbeidssøkerperiodeObserver skalIkkeHaSendtOvertakelseFor this
            }

        @Test
        fun `behandler dagpengermeldegruppe hendelse for bruker som oppfyller kravet`() =
            arbeidssøker {
                behandle(meldepliktHendelse(status = true))
                behandle(dagpengerMeldegruppeHendelse())

                status shouldBe DAGPENGERBRUKER
                arbeidssøkerperiodeObserver skalHaSendtOvertakelseFor this
            }
    }

    @Nested
    inner class AnnenMeldegruppeHendelser {
        @Test
        fun `behandler AnnenMeldegruppeHendelse for bruker som vi allerede har tatt ansvar for arbeidssøkerbekreftelse`() =
            arbeidssøker(overtattBekreftelse = true) {
                behandle(meldepliktHendelse(status = true))
                behandle(dagpengerMeldegruppeHendelse(startTidspunkt = nå))
                behandle(annenMeldegruppeHendelse(startTidspunkt = senere))

                status shouldBe IKKE_DAGPENGERBRUKER
                arbeidssøkerperiodeObserver skalHaFrasagtAnsvaretFor this
            }

        @Test
        fun `behandler AnnenMeldegruppeHendelse for bruker som vi ikke har ansvar for arbeidssøkerbekreftelse`() =
            arbeidssøker(overtattBekreftelse = false) {
                setMeldeplikt(true)
                statusHistorikk.put(tidligere, DAGPENGERBRUKER)

                behandle(annenMeldegruppeHendelse())

                status shouldBe IKKE_DAGPENGERBRUKER
                arbeidssøkerperioder.gjeldende?.overtattBekreftelse shouldBe false
            }
    }

    @Nested
    inner class MeldepliktHendelser {
        @Test
        fun `behandler MeldepliktHendelse for bruker som oppfyller kravet`() =
            arbeidssøker(overtattBekreftelse = false) {
                setMeldegruppe("DAGP")

                behandle(meldepliktHendelse(status = true))

                status shouldBe DAGPENGERBRUKER
                arbeidssøkerperiodeObserver skalHaSendtOvertakelseFor this
            }

        @Test
        fun `behandler MeldepliktHendelse for bruker som ikke oppfyller kravet`() =
            arbeidssøker(overtattBekreftelse = false) {
                setMeldegruppe("ARBS")

                behandle(meldepliktHendelse(status = true))

                status shouldBe IKKE_DAGPENGERBRUKER
                arbeidssøkerperiodeObserver skalIkkeHaSendtOvertakelseFor this
            }

        @Test
        fun `behandler MeldepliktHendelse for Dagpengerbruker som ikke lenger oppfyller kravet `() =
            arbeidssøker {
                behandle(meldepliktHendelse(status = true))
                behandle(dagpengerMeldegruppeHendelse(startTidspunkt = nå))

                behandle(annenMeldegruppeHendelse(startTidspunkt = senere))
                behandle(meldepliktHendelse(status = true))

                status shouldBe IKKE_DAGPENGERBRUKER
            }
    }

    @Nested
    inner class ArbeidsøkerperiodeHendelser {
        @Test
        fun `behandler startet arbeidssøker hendelser for bruker som ikke oppfyller kravet`() =
            testPerson {
                behandle(startetArbeidssøkerperiodeHendelse())

                status shouldBe IKKE_DAGPENGERBRUKER
//                arbeidssøkerperioder.gjeldende?.overtattBekreftelse shouldBe null
//                arbeidssøkerperiodeObserver skalIkkeHaSendtOvertakelseFor this
            }

        @Test
        fun `behandler StartetArbeidssøkerperiodeHendelse for bruker som oppfyller kravet`() =
            testPerson {
                behandle(meldepliktHendelse(status = true))
                behandle(dagpengerMeldegruppeHendelse())
                behandle(startetArbeidssøkerperiodeHendelse())

                status shouldBe DAGPENGERBRUKER
                arbeidssøkerperiodeObserver skalHaSendtOvertakelseFor this
            }

        @Test
        fun `behandler avsluttet arbeidssøker hendelser for Dagpengerbruker`() =
            arbeidssøker(overtattBekreftelse = true) {
                behandle(meldepliktHendelse(status = true))
                behandle(dagpengerMeldegruppeHendelse())
                behandle(avsluttetArbeidssøkerperiodeHendelse())

                status shouldBe IKKE_DAGPENGERBRUKER
                arbeidssøkerperioder.find { it.periodeId == periodeId }?.overtattBekreftelse shouldBe false
            }
    }

    @Nested
    inner class IkkeMeldtSegPå21DagerHendelser {
        @Test
        fun `behandler ikke_meldt_seg_på_21_dager hendelse`() =
            arbeidssøker(overtattBekreftelse = true) {
                behandle(ikkeMeldtSegPå21DagerHendelse())
                this.arbeidssøkerperioder.gjeldende?.årsakTilUtmelding shouldBe
                    Arbeidssøkerperiode.ÅrsakTilUtmelding.IKKE_MELDT_SEG_PÅ_21_DAGER
                arbeidssøkerperiodeObserver skalHaFrasagtSegAnsvaretMedFristBruttFor this
            }
    }

    private fun testPerson(block: Person.() -> Unit) {
        Person(ident)
            .apply { addObserver(arbeidssøkerperiodeObserver) }
            .apply(block)
    }

    private fun arbeidssøker(
        overtattBekreftelse: Boolean = false,
        block: Person.() -> Unit,
    ) {
        Person(ident)
            .apply { addObserver(arbeidssøkerperiodeObserver) }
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

    private fun søknadHendelse(
        dato: LocalDateTime = nå,
        referanseId: String = "123",
        korrelasjonsId: UUID = UUID.randomUUID(),
    ) = SøknadHendelse(
        korrelasjonsId = korrelasjonsId,
        ident = ident,
        motattTidspunkt = dato,
        startTidspunkt = dato,
        referanseId = referanseId,
    )

    private fun vedtakHendelse(
        dato: LocalDateTime = nå,
        startTidspunkt: LocalDateTime,
        sluttTidspunkt: LocalDateTime? = null,
        referanseId: String = "123",
        utfall: Boolean,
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

    private fun meldepliktHendelse(
        dato: LocalDateTime = nå,
        status: Boolean = false,
        korrelasjonsId: UUID = UUID.randomUUID(),
    ) = MeldepliktHendelse(
        korrelasjonsId = korrelasjonsId,
        ident = ident,
        motattTidspunkt = dato,
        referanseId = "123",
        startTidspunkt = dato.plusDays(1),
        sluttTidspunkt = null,
        statusMeldeplikt = status,
        harMeldtSeg = true,
    )

    private fun startetArbeidssøkerperiodeHendelse() =
        StartetArbeidssøkerperiodeHendelse(
            korrelasjonsId = UUID.randomUUID(),
            periodeId = UUID.randomUUID(),
            ident = ident,
            motattTidspunkt = nå,
            startTidspunkt = tidligere,
        )

    private fun avsluttetArbeidssøkerperiodeHendelse() =
        AvsluttetArbeidssøkerperiodeHendelse(
            korrelasjonsId = UUID.randomUUID(),
            periodeId = periodeId,
            ident = ident,
            startTidspunkt = tidligere,
            sluttTidspunkt = nå,
            motattTidspunkt = nå,
        )

    private fun ikkeMeldtSegPå21DagerHendelse() =
        IkkeMeldtSegPå21DagerHendelse(
            korrelasjonsId = UUID.randomUUID(),
            ident = ident,
            motattTidspunkt = nå,
            startTidspunkt = nå,
            referanseId = UUID.randomUUID().toString(),
        )
}

infix fun PersonObserver.skalHaSendtOvertakelseFor(person: Person) {
    verify(exactly = 1) { sendOvertakelsesmelding(person, any()) }
}

infix fun PersonObserver.skalIkkeHaSendtOvertakelseFor(person: Person) {
    verify(exactly = 0) { sendOvertakelsesmelding(person, any()) }
}

infix fun PersonObserver.skalHaFrasagtAnsvaretFor(person: Person) {
    verify(exactly = 1) { sendFrasigelsesmelding(person, false, any()) }
}

infix fun PersonObserver.skalHaFrasagtSegAnsvaretMedFristBruttFor(person: Person) {
    verify(exactly = 1) { sendFrasigelsesmelding(person, true, any()) }
}

infix fun Person.skalHaSendtStartMeldingFor(periode: Periode) {
    verify(exactly = 1) { sendStartMeldingTilMeldekortregister(periode.startTidspunkt, periode.sluttTidspunkt, any()) }
}

infix fun Person.skalHaSendtStoppMeldingFor(periode: Periode) {
    verify(
        exactly = 1,
    ) { sendStoppMeldingTilMeldekortregister(periode.startTidspunkt, periode.sluttTidspunkt, requireNotNull(periode.harRett), any()) }
}

infix fun Person.skalIkkeHaSendtStoppMeldingFor(periode: Periode) {
    verify(exactly = 0) { sendStoppMeldingTilMeldekortregister(periode.startTidspunkt, periode.sluttTidspunkt, any(), any()) }
}

data class Periode(
    val startTidspunkt: LocalDateTime,
    val sluttTidspunkt: LocalDateTime? = null,
    val harRett: Boolean? = null,
)
