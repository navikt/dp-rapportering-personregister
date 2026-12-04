package no.nav.dagpenger.rapportering.personregister.modell.hendelser

import io.kotest.matchers.shouldBe
import io.mockk.mockk
import io.mockk.verify
import no.nav.dagpenger.rapportering.personregister.modell.AnsvarligSystem
import no.nav.dagpenger.rapportering.personregister.modell.Arbeidssøkerperiode
import no.nav.dagpenger.rapportering.personregister.modell.PersonObserver
import no.nav.dagpenger.rapportering.personregister.modell.Status.DAGPENGERBRUKER
import no.nav.dagpenger.rapportering.personregister.modell.Status.IKKE_DAGPENGERBRUKER
import no.nav.dagpenger.rapportering.personregister.modell.helper.avsluttetArbeidssøkerperiodeHendelse
import no.nav.dagpenger.rapportering.personregister.modell.helper.dagpengerMeldegruppeHendelse
import no.nav.dagpenger.rapportering.personregister.modell.helper.meldepliktHendelse
import no.nav.dagpenger.rapportering.personregister.modell.helper.startetArbeidssøkerperiodeHendelse
import no.nav.dagpenger.rapportering.personregister.modell.helper.søknadHendelse
import no.nav.dagpenger.rapportering.personregister.modell.helper.testPerson
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

class StartetArbeidssøkerperiodeHendelseTest {
    @Test
    fun `skal legge til ny periode når ingen aktiv periode eksisterer`() {
        testPerson {
            val periodeId = UUID.randomUUID()

            behandle(startetArbeidssøkerperiodeHendelse(periodeId = periodeId))

            arbeidssøkerperioder.size shouldBe 1
            arbeidssøkerperioder.first().periodeId shouldBe periodeId
        }
    }

    @Test
    fun `skal avslutte eksisterende aktiv periode før ny legges til`() {
        testPerson {
            val periodeId1 = UUID.randomUUID()
            val periodeId2 = UUID.randomUUID()

            val startTidspunkt1 = LocalDateTime.now().minusDays(10)
            val sluttTidspunkt1 = LocalDateTime.now().minusDays(2)
            val startTidspunkt2 = LocalDateTime.now().minusDays(1)

            val arbeidssøkerperiode1 =
                Arbeidssøkerperiode(
                    periodeId = periodeId1,
                    ident = ident,
                    startTidspunkt = startTidspunkt1,
                    sluttTidspunkt = null,
                    overtattBekreftelse = true,
                )
            arbeidssøkerperioder.add(arbeidssøkerperiode1)

            behandle(
                startetArbeidssøkerperiodeHendelse(
                    periodeId = periodeId2,
                    startTidspunkt = startTidspunkt2,
                    arbeidssøkerperioder = listOf(arbeidssøkerperiode1.copy(sluttTidspunkt = sluttTidspunkt1)),
                ),
            )

            arbeidssøkerperioder.size shouldBe 2
            arbeidssøkerperioder.first().periodeId shouldBe periodeId1
            arbeidssøkerperioder.first().startTidspunkt shouldBe startTidspunkt1
            arbeidssøkerperioder.first().sluttTidspunkt shouldBe sluttTidspunkt1
            arbeidssøkerperioder.first().overtattBekreftelse shouldBe false
            arbeidssøkerperioder.last().periodeId shouldBe periodeId2
            arbeidssøkerperioder.last().startTidspunkt shouldBe startTidspunkt2
            arbeidssøkerperioder.last().sluttTidspunkt shouldBe null
            arbeidssøkerperioder.last().overtattBekreftelse shouldBe null
        }
    }

    @Test
    fun `skal avslutte eksisterende aktiv periode før ny legges til selv om vi ikke kan finne sluttTidspunkt`() {
        testPerson {
            val periodeId1 = UUID.randomUUID()
            val periodeId2 = UUID.randomUUID()

            val startTidspunkt1 = LocalDateTime.now().minusDays(10)
            val startTidspunkt2 = LocalDateTime.now().minusDays(1)

            val arbeidssøkerperiode1 =
                Arbeidssøkerperiode(
                    periodeId = periodeId1,
                    ident = ident,
                    startTidspunkt = startTidspunkt1,
                    sluttTidspunkt = null,
                    overtattBekreftelse = true,
                )
            arbeidssøkerperioder.add(arbeidssøkerperiode1)

            behandle(
                startetArbeidssøkerperiodeHendelse(
                    periodeId = periodeId2,
                    startTidspunkt = startTidspunkt2,
                    arbeidssøkerperioder = listOf(arbeidssøkerperiode1),
                ),
            )

            arbeidssøkerperioder.size shouldBe 2
            arbeidssøkerperioder.first().periodeId shouldBe periodeId1
            arbeidssøkerperioder.first().startTidspunkt shouldBe startTidspunkt1
            arbeidssøkerperioder.first().sluttTidspunkt!!.toLocalDate() shouldBe LocalDate.now()
            arbeidssøkerperioder.first().overtattBekreftelse shouldBe false
            arbeidssøkerperioder.last().periodeId shouldBe periodeId2
            arbeidssøkerperioder.last().startTidspunkt shouldBe startTidspunkt2
            arbeidssøkerperioder.last().sluttTidspunkt shouldBe null
            arbeidssøkerperioder.last().overtattBekreftelse shouldBe null
        }
    }

    @Test
    fun `skal ikke oppdatere allerede utfylte sluttTidspunkt-feltet for eksisterende aktiv periode når ny legges til`() {
        testPerson {
            val periodeId1 = UUID.randomUUID()
            val periodeId2 = UUID.randomUUID()

            val startTidspunkt1 = LocalDateTime.now().minusDays(10)
            val sluttTidspunkt1 = LocalDateTime.now().minusDays(2)
            val startTidspunkt2 = LocalDateTime.now().minusDays(1)

            arbeidssøkerperioder.add(
                Arbeidssøkerperiode(
                    periodeId = periodeId1,
                    ident = ident,
                    startTidspunkt = startTidspunkt1,
                    sluttTidspunkt = sluttTidspunkt1,
                    overtattBekreftelse = true,
                ),
            )

            behandle(
                avsluttetArbeidssøkerperiodeHendelse(
                    periodeId = periodeId1,
                    startTidspunkt = startTidspunkt1,
                    sluttTidspunkt = sluttTidspunkt1,
                ),
            )
            behandle(startetArbeidssøkerperiodeHendelse(periodeId = periodeId2, startTidspunkt = startTidspunkt2))

            arbeidssøkerperioder.size shouldBe 2
            arbeidssøkerperioder.first().periodeId shouldBe periodeId1
            arbeidssøkerperioder.first().startTidspunkt shouldBe startTidspunkt1
            arbeidssøkerperioder.first().sluttTidspunkt shouldBe sluttTidspunkt1
            arbeidssøkerperioder.first().overtattBekreftelse shouldBe false
            arbeidssøkerperioder.last().periodeId shouldBe periodeId2
            arbeidssøkerperioder.last().startTidspunkt shouldBe startTidspunkt2
            arbeidssøkerperioder.last().sluttTidspunkt shouldBe null
            arbeidssøkerperioder.last().overtattBekreftelse shouldBe null
        }
    }

    @Test
    fun `skal ikke legge til duplikatperiode`() {
        val periodeId = UUID.randomUUID()

        testPerson {
            arbeidssøkerperioder.add(
                Arbeidssøkerperiode(
                    periodeId = periodeId,
                    ident = "12345",
                    startTidspunkt = LocalDateTime.now(),
                    sluttTidspunkt = null,
                    overtattBekreftelse = false,
                ),
            )

            behandle(startetArbeidssøkerperiodeHendelse(periodeId = periodeId))
            arbeidssøkerperioder.size shouldBe 1
        }
    }

    @Test
    fun `behandler startet arbeidssøker hendelser for bruker som ikke oppfyller kravet`() =
        testPerson {
            behandle(startetArbeidssøkerperiodeHendelse())

            status shouldBe IKKE_DAGPENGERBRUKER
        }

    @Test
    fun `behandler StartetArbeidssøkerperiodeHendelse for bruker som oppfyller kravet`() =
        testPerson {
            behandle(meldepliktHendelse(status = true))
            behandle(dagpengerMeldegruppeHendelse())
            behandle(startetArbeidssøkerperiodeHendelse())

            status shouldBe DAGPENGERBRUKER
        }

    @Suppress("ktlint:standard:max-line-length")
    @Test
    fun `setter harRettTilDp og sender startmelding med nyeste søknadsdato når bruker registreres som arbeidssøker og ansvarlig system er DP`() {
        val korrelasjonsId = UUID.randomUUID()
        val observer = mockk<PersonObserver>(relaxed = true)
        val eldsteSøknadTidspunkt = LocalDateTime.now().minusDays(2)
        val nyesteSøknadTidspunkt = LocalDateTime.now().minusDays(1)

        testPerson {
            addObserver(observer)
            setAnsvarligSystem(AnsvarligSystem.DP)
            hendelser.add(søknadHendelse(startTidspunkt = eldsteSøknadTidspunkt, referanseId = "soknad-1"))
            hendelser.add(søknadHendelse(startTidspunkt = nyesteSøknadTidspunkt, referanseId = "soknad-2"))

            behandle(startetArbeidssøkerperiodeHendelse(korrelasjonsId = korrelasjonsId))

            harRettTilDp shouldBe true
            verify(exactly = 1) {
                observer.sendStartMeldingTilMeldekortregister(
                    person = any(),
                    fraOgMed = nyesteSøknadTidspunkt,
                    tilOgMed = null,
                    korrelasjonsId = korrelasjonsId,
                )
            }
        }
    }

    @Test
    fun `sender ikke startmelding og setter ikke harRettTilDp når søknad ikke finnes`() {
        val observer = mockk<PersonObserver>(relaxed = true)

        testPerson {
            addObserver(observer)
            setAnsvarligSystem(AnsvarligSystem.DP)

            behandle(startetArbeidssøkerperiodeHendelse())

            harRettTilDp shouldBe false
            verify(exactly = 0) { observer.sendStartMeldingTilMeldekortregister(any(), any(), any(), any()) }
        }
    }

    @Test
    fun `sender ikke startmelding når harRettTilDp allerede er true`() {
        val observer = mockk<PersonObserver>(relaxed = true)
        val søknadTidspunkt = LocalDateTime.now().minusDays(2)

        testPerson {
            addObserver(observer)
            setAnsvarligSystem(AnsvarligSystem.DP)
            setHarRettTilDp(true)
            hendelser.add(søknadHendelse(startTidspunkt = søknadTidspunkt, referanseId = "soknad-1"))

            behandle(startetArbeidssøkerperiodeHendelse())

            harRettTilDp shouldBe true
            verify(exactly = 0) {
                observer.sendStartMeldingTilMeldekortregister(any(), any(), any(), any())
            }
        }
    }

    @Test
    fun `sender ikke startmelding når det finnes et vedtak som gjelder på eller etter søknadsdatoen`() {
        val korrelasjonsId = UUID.randomUUID()
        val observer = mockk<PersonObserver>(relaxed = true)
        val søknadTidspunkt = LocalDateTime.now().minusDays(5)
        val vedtakStartTidspunkt = LocalDateTime.now().minusDays(10)
        val vedtakSluttTidspunkt = LocalDateTime.now().plusDays(30)

        testPerson {
            addObserver(observer)
            setAnsvarligSystem(AnsvarligSystem.DP)
            hendelser.add(søknadHendelse(startTidspunkt = søknadTidspunkt, referanseId = "soknad-1"))
            hendelser.add(
                VedtakHendelse(
                    korrelasjonsId = UUID.randomUUID(),
                    ident = ident,
                    motattTidspunkt = LocalDateTime.now().minusDays(20),
                    startTidspunkt = vedtakStartTidspunkt,
                    referanseId = "vedtak-1",
                    sluttTidspunkt = vedtakSluttTidspunkt,
                    utfall = false,
                    behandlingskjedeId = null,
                ),
            )

            behandle(startetArbeidssøkerperiodeHendelse(korrelasjonsId = korrelasjonsId))

            harRettTilDp shouldBe false
            verify(exactly = 0) {
                observer.sendStartMeldingTilMeldekortregister(any(), any(), any(), any())
            }
        }
    }

    @Test
    fun `sender startmelding når eksisterende vedtak er før søknadsdatoen`() {
        val korrelasjonsId = UUID.randomUUID()
        val observer = mockk<PersonObserver>(relaxed = true)
        val søknadTidspunkt = LocalDateTime.now().minusDays(5)
        val vedtakStartTidspunkt = LocalDateTime.now().minusDays(20)
        val vedtakSluttTidspunkt = LocalDateTime.now().minusDays(6)

        testPerson {
            addObserver(observer)
            setAnsvarligSystem(AnsvarligSystem.DP)
            hendelser.add(søknadHendelse(startTidspunkt = søknadTidspunkt, referanseId = "soknad-1"))
            hendelser.add(
                VedtakHendelse(
                    korrelasjonsId = UUID.randomUUID(),
                    ident = ident,
                    motattTidspunkt = LocalDateTime.now().minusDays(25),
                    startTidspunkt = vedtakStartTidspunkt,
                    referanseId = "vedtak-1",
                    sluttTidspunkt = vedtakSluttTidspunkt,
                    utfall = false,
                    behandlingskjedeId = null,
                ),
            )

            behandle(startetArbeidssøkerperiodeHendelse(korrelasjonsId = korrelasjonsId))

            harRettTilDp shouldBe true
            verify(exactly = 1) {
                observer.sendStartMeldingTilMeldekortregister(
                    person = any(),
                    fraOgMed = søknadTidspunkt,
                    tilOgMed = null,
                    korrelasjonsId = korrelasjonsId,
                )
            }
        }
    }

    @Test
    fun `sender ikke startmelding når vedtaket gjelder tidligere samme dag som søknadstidspunkt`() {
        val korrelasjonsId = UUID.randomUUID()
        val observer = mockk<PersonObserver>(relaxed = true)
        val søknadTidspunkt = LocalDateTime.of(2026, 10, 15, 23, 0)
        val vedtakStartTidspunkt = LocalDateTime.of(2026, 10, 15, 0, 30)
        val vedtakSluttTidspunkt = LocalDateTime.of(2026, 10, 20, 12, 0)

        testPerson {
            addObserver(observer)
            setAnsvarligSystem(AnsvarligSystem.DP)
            hendelser.add(søknadHendelse(startTidspunkt = søknadTidspunkt, referanseId = "soknad-1"))
            hendelser.add(
                VedtakHendelse(
                    korrelasjonsId = UUID.randomUUID(),
                    ident = ident,
                    motattTidspunkt = LocalDateTime.of(2026, 10, 14, 12, 0),
                    startTidspunkt = vedtakStartTidspunkt,
                    referanseId = "vedtak-1",
                    sluttTidspunkt = vedtakSluttTidspunkt,
                    utfall = false,
                    behandlingskjedeId = null,
                ),
            )

            behandle(startetArbeidssøkerperiodeHendelse(korrelasjonsId = korrelasjonsId))

            harRettTilDp shouldBe false
            verify(exactly = 0) {
                observer.sendStartMeldingTilMeldekortregister(any(), any(), any(), any())
            }
        }
    }
}
