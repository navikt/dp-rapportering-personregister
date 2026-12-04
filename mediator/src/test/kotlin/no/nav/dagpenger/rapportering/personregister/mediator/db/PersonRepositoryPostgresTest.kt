package no.nav.dagpenger.rapportering.personregister.mediator.db

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.date.after
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotliquery.queryOf
import kotliquery.sessionOf
import no.nav.dagpenger.rapportering.personregister.mediator.Configuration.defaultObjectMapper
import no.nav.dagpenger.rapportering.personregister.mediator.db.Postgres.dataSource
import no.nav.dagpenger.rapportering.personregister.mediator.db.Postgres.withMigratedDb
import no.nav.dagpenger.rapportering.personregister.mediator.utils.MetrikkerTestUtil.actionTimer
import no.nav.dagpenger.rapportering.personregister.mediator.utils.UUIDv7
import no.nav.dagpenger.rapportering.personregister.modell.AnsvarligSystem
import no.nav.dagpenger.rapportering.personregister.modell.Arbeidssøkerperiode
import no.nav.dagpenger.rapportering.personregister.modell.Arbeidssøkerperiode.ÅrsakTilUtmelding
import no.nav.dagpenger.rapportering.personregister.modell.Person
import no.nav.dagpenger.rapportering.personregister.modell.Status
import no.nav.dagpenger.rapportering.personregister.modell.Status.DAGPENGERBRUKER
import no.nav.dagpenger.rapportering.personregister.modell.Status.IKKE_DAGPENGERBRUKER
import no.nav.dagpenger.rapportering.personregister.modell.TemporalCollection
import no.nav.dagpenger.rapportering.personregister.modell.gjeldende
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.AnnenMeldegruppeHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.DagpengerMeldegruppeHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.Hendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.MeldepliktHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.SøknadHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.VedtakHendelse
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

class PersonRepositoryPostgresTest {
    private val personRepository = PersonRepositoryPostgres(dataSource, actionTimer)
    private val ident = "12345678901"
    private val tidspunkt = LocalDateTime.parse("2026-04-27T15:31:18")

    @Test
    fun `kan lagre og hente komplett person`() =
        withMigratedDb {
            val person =
                testPerson(
                    hendelser = mutableListOf(søknadHendelse()),
                    arbeidssøkerperiode = mutableListOf(opprettArbeidssøkerperiode()),
                )
            personRepository.lagrePerson(person)

            personRepository.hentPerson(ident)?.apply {
                ident shouldBe person.ident
                hendelser shouldBe person.hendelser
                status shouldBe person.status
                arbeidssøkerperioder shouldBe person.arbeidssøkerperioder
            }
        }

    @Test
    fun `kan oppdatere person`() =
        withMigratedDb {
            val person =
                testPerson(
                    hendelser = mutableListOf(søknadHendelse()),
                    arbeidssøkerperiode = mutableListOf(opprettArbeidssøkerperiode()),
                )
            personRepository.lagrePerson(person)

            val nyHendelse = meldegruppeHendelse()
            person.hendelser.add(nyHendelse)
            person.setMeldeplikt(true)
            personRepository.oppdaterPerson(person)

            personRepository.hentPerson(ident)?.apply {
                hendelser shouldBe listOf(person.hendelser.first(), nyHendelse)
            }
        }

    @Test
    fun `oppdatering av ikke-eksisterende person kaster IllegalStateException`() =
        withMigratedDb {
            shouldThrow<IllegalStateException> { personRepository.oppdaterPerson(Person(ident)) }
        }

    @Test
    fun `kan ikke hente ikke-eksisterende person`() =
        withMigratedDb {
            personRepository.hentPerson(ident) shouldBe null
        }

    @Test
    fun `kan sjekke om person finnes`() =
        withMigratedDb {
            val person = Person(ident)
            personRepository.finnesPerson(ident) shouldBe false
            personRepository.lagrePerson(person)
            personRepository.finnesPerson(ident) shouldBe true
        }

    @Test
    fun `kan hente antall personer og hendelser`() =
        withMigratedDb {
            val person = testPerson(hendelser = mutableListOf(søknadHendelse()))
            personRepository.lagrePerson(person)
            personRepository.hentAntallPersoner() shouldBe 1
            personRepository.hentAntallHendelser() shouldBe person.hendelser.size
        }

    @Test
    fun `behandlingskjedeId bevares ved lagring og henting av fremtidig vedtakhendelse`() =
        withMigratedDb {
            val behandlingskjedeId = UUID.randomUUID().toString()
            val person = Person(ident = ident)
            personRepository.lagrePerson(person)
            val hendelse =
                VedtakHendelse(
                    ident = ident,
                    motattTidspunkt = tidspunkt,
                    startTidspunkt = tidspunkt.minusDays(1),
                    referanseId = UUIDv7.newUuid().toString(),
                    korrelasjonsId = UUIDv7.newUuid(),
                    utfall = true,
                    behandlingskjedeId = behandlingskjedeId,
                )
            personRepository.lagreFremtidigHendelse(hendelse)

            val hentet = personRepository.hentHendelserSomSkalAktiveres()
            hentet shouldHaveSize 1
            (hentet.first() as VedtakHendelse).behandlingskjedeId shouldBe behandlingskjedeId
        }

    @Test
    fun `fremtidig vedtakhendelse uten behandlingskjedeId i databasen deserialiseres uten feil`() =
        withMigratedDb {
            val person = Person(ident = ident)
            personRepository.lagrePerson(person)
            val hendelse =
                VedtakHendelse(
                    ident = ident,
                    motattTidspunkt = tidspunkt,
                    startTidspunkt = tidspunkt.minusDays(1),
                    referanseId = UUIDv7.newUuid().toString(),
                    korrelasjonsId = UUIDv7.newUuid(),
                    utfall = true,
                    behandlingskjedeId = null,
                )
            personRepository.lagreFremtidigHendelse(hendelse)

            val hentet = personRepository.hentHendelserSomSkalAktiveres()
            hentet shouldHaveSize 1
            (hentet.first() as VedtakHendelse).behandlingskjedeId shouldBe null
        }

    @Test
    fun `kan lagre, hente og slette fremtidige hendelser`() =
        withMigratedDb {
            val person = Person(ident = ident)
            val meldepliktHendelse = meldepliktHendelse(ident)
            val meldegruppeHendelse = meldegruppeHendelse()

            personRepository.lagrePerson(person)
            personRepository.lagreFremtidigHendelse(meldegruppeHendelse)
            personRepository.lagreFremtidigHendelse(meldepliktHendelse)

            with(personRepository.hentHendelserSomSkalAktiveres()) {
                size shouldBe 2
                any { it.javaClass == MeldepliktHendelse::class.java } shouldBe true
                any { it.javaClass == DagpengerMeldegruppeHendelse::class.java } shouldBe true
            }

            personRepository.slettFremtidigHendelse(meldepliktHendelse.referanseId)
            personRepository.slettFremtidigHendelse(meldegruppeHendelse.referanseId)

            personRepository.hentHendelserSomSkalAktiveres().size shouldBe 0
        }

    @Test
    fun `kan slette fremtidige Arena hendelser`() =
        withMigratedDb {
            val ident2 = "12345678902"

            val person1 = Person(ident = ident)
            val person2 = Person(ident = ident2)

            val meldepliktHendelse = meldepliktHendelse(ident, "MP123456789")
            val meldegruppeHendelse = meldegruppeHendelse("MG123456789")
            val ikkeArenaHendelse =
                VedtakHendelse(
                    korrelasjonsId = UUIDv7.newUuid(),
                    ident = ident,
                    motattTidspunkt = tidspunkt,
                    startTidspunkt = tidspunkt.plusSeconds(1),
                    referanseId = UUIDv7.newUuid().toString(),
                    utfall = true,
                    behandlingskjedeId = "behandlingskjedeId",
                )

            personRepository.lagrePerson(person1)
            personRepository.lagreFremtidigHendelse(meldepliktHendelse)
            personRepository.lagreFremtidigHendelse(meldegruppeHendelse)
            personRepository.lagreFremtidigHendelse(ikkeArenaHendelse)

            val meldepliktHendelse2 = meldepliktHendelse(ident2)
            personRepository.lagrePerson(person2)
            personRepository.lagreFremtidigHendelse(meldepliktHendelse2)

            with(personRepository.hentHendelserSomSkalAktiveres()) {
                size shouldBe 4
                any { it.javaClass == MeldepliktHendelse::class.java } shouldBe true
                any { it.javaClass == DagpengerMeldegruppeHendelse::class.java } shouldBe true
                any { it.javaClass == VedtakHendelse::class.java } shouldBe true
            }

            personRepository.slettFremtidigeArenaHendelser(ident)

            // Sjekker at vi har fortsatt ikke-arena hendelse og annen persons hendelse
            with(personRepository.hentHendelserSomSkalAktiveres()) {
                size shouldBe 2
                any { it.javaClass == VedtakHendelse::class.java } shouldBe true
                any { it.javaClass == MeldepliktHendelse::class.java } shouldBe true
                any { it.ident == ident } shouldBe true
                any { it.ident == ident2 } shouldBe true
            }
        }

    @Test
    fun `slettFremtidigeVedtakHendelser sletter hendelse med angitt behandlingskjedeId`() =
        withMigratedDb {
            val person = Person(ident)
            val behandlingskjedeId = UUID.randomUUID().toString()
            val hendelse =
                VedtakHendelse(
                    ident = ident,
                    motattTidspunkt = tidspunkt,
                    startTidspunkt = tidspunkt.plusDays(1),
                    referanseId = UUIDv7.newUuid().toString(),
                    korrelasjonsId = UUIDv7.newUuid(),
                    utfall = true,
                    behandlingskjedeId = behandlingskjedeId,
                )

            personRepository.lagrePerson(person)
            personRepository.lagreFremtidigHendelse(hendelse)
            personRepository.hentHendelserSomSkalAktiveres() shouldHaveSize 1

            val antallSlettet = personRepository.slettFremtidigeVedtakHendelser(ident, behandlingskjedeId)

            antallSlettet shouldBe 1
            personRepository.hentHendelserSomSkalAktiveres() shouldHaveSize 0
        }

    @Test
    fun `slettFremtidigeVedtakHendelser sletter hendelse uten behandlingskjedeId i extra`() =
        withMigratedDb {
            val person = Person(ident)
            val hendelse =
                VedtakHendelse(
                    ident = ident,
                    motattTidspunkt = tidspunkt,
                    startTidspunkt = tidspunkt.plusDays(1),
                    referanseId = UUIDv7.newUuid().toString(),
                    korrelasjonsId = UUIDv7.newUuid(),
                    utfall = true,
                    behandlingskjedeId = null,
                )

            personRepository.lagrePerson(person)
            personRepository.lagreFremtidigHendelse(hendelse)

            personRepository.hentHendelserSomSkalAktiveres() shouldHaveSize 1

            val antallSlettet = personRepository.slettFremtidigeVedtakHendelser(ident, "ukjent-kjedeId")

            antallSlettet shouldBe 1
            personRepository.hentHendelserSomSkalAktiveres() shouldHaveSize 0
        }

    @Test
    fun `slettFremtidigeVedtakHendelser beholder hendelse med annen behandlingskjedeId`() =
        withMigratedDb {
            val person = Person(ident)
            val annenKjedeId = "annen-kjedeId"
            val hendelseSomSkalBeholdes =
                VedtakHendelse(
                    ident = ident,
                    motattTidspunkt = tidspunkt,
                    startTidspunkt = tidspunkt.plusDays(1),
                    referanseId = UUIDv7.newUuid().toString(),
                    korrelasjonsId = UUIDv7.newUuid(),
                    utfall = true,
                    behandlingskjedeId = annenKjedeId,
                )

            personRepository.lagrePerson(person)
            personRepository.lagreFremtidigHendelse(hendelseSomSkalBeholdes)
            personRepository.hentHendelserSomSkalAktiveres() shouldHaveSize 1

            val antallSlettet = personRepository.slettFremtidigeVedtakHendelser(ident, "ukjent-kjedeId")

            antallSlettet shouldBe 0
            personRepository.hentHendelserSomSkalAktiveres() shouldHaveSize 1
        }

    @Test
    fun `slettFremtidigeVedtakHendelser beholder hendelser av andre typer`() =
        withMigratedDb {
            val person = Person(ident)
            val behandlingskjedeId = UUID.randomUUID().toString()
            val vedtakHendelse =
                VedtakHendelse(
                    ident = ident,
                    motattTidspunkt = tidspunkt,
                    startTidspunkt = tidspunkt.plusDays(1),
                    referanseId = UUIDv7.newUuid().toString(),
                    korrelasjonsId = UUIDv7.newUuid(),
                    utfall = true,
                    behandlingskjedeId = behandlingskjedeId,
                )
            val meldegruppeHendelse = meldegruppeHendelse()

            personRepository.lagrePerson(person)
            personRepository.lagreFremtidigHendelse(vedtakHendelse)
            personRepository.lagreFremtidigHendelse(meldegruppeHendelse)
            personRepository.hentHendelserSomSkalAktiveres() shouldHaveSize 2

            val antallSlettet = personRepository.slettFremtidigeVedtakHendelser(ident, behandlingskjedeId)

            antallSlettet shouldBe 1
            with(personRepository.hentHendelserSomSkalAktiveres()) {
                shouldHaveSize(1)
                first().javaClass shouldBe DagpengerMeldegruppeHendelse::class.java
            }
        }

    @Test
    fun `hendelser med samme referanse overskriver hverandre`() =
        withMigratedDb {
            val person = Person(ident)
            val referanseId = UUIDv7.newUuid().toString()
            val førsteHendelse = meldegruppeHendelse(referanseId)
            val nyHendelse = meldepliktHendelse(ident, referanseId)

            personRepository.lagrePerson(person)
            personRepository.lagreFremtidigHendelse(førsteHendelse)
            personRepository.hentHendelserSomSkalAktiveres().first().javaClass shouldBe førsteHendelse.javaClass

            personRepository.lagreFremtidigHendelse(nyHendelse)
            personRepository.hentHendelserSomSkalAktiveres().first().javaClass shouldBe nyHendelse.javaClass
        }

    @Test
    fun `hentHendelserSomSkalAktiveres inkluderer vedtakHendelse for fremtidig stans med sluttTidspunkt i fortid`() =
        withMigratedDb {
            val person = Person(ident)
            val startTidspunktIFortid = LocalDateTime.now().minusDays(10)
            val sluttTidspunktIFortid = LocalDateTime.now().minusDays(1)

            val fremtidigStansVedtak =
                VedtakHendelse.medFremtidigStans(
                    korrelasjonsId = UUIDv7.newUuid(),
                    ident = ident,
                    startTidspunkt = startTidspunktIFortid,
                    sluttTidspunkt = sluttTidspunktIFortid,
                    referanseId = UUIDv7.newUuid().toString(),
                    utfall = false,
                    behandlingskjedeId = "behandlingskjedeId",
                )

            personRepository.lagrePerson(person)
            personRepository.lagreFremtidigHendelse(fremtidigStansVedtak)

            with(personRepository.hentHendelserSomSkalAktiveres()) {
                size shouldBe 1
                first().referanseId shouldBe fremtidigStansVedtak.referanseId
            }
        }

    @Test
    fun `hentHendelserSomSkalAktiveres henter ikke vedtakHendelse for fremtidig stans med sluttTidspunkt i dag`() =
        withMigratedDb {
            val person = Person(ident)

            val fremtidigStansVedtak =
                VedtakHendelse.medFremtidigStans(
                    korrelasjonsId = UUIDv7.newUuid(),
                    ident = ident,
                    startTidspunkt = LocalDate.now().atStartOfDay(),
                    sluttTidspunkt = LocalDate.now().atStartOfDay(),
                    referanseId = UUIDv7.newUuid().toString(),
                    utfall = false,
                    behandlingskjedeId = "behandlingskjedeId",
                )

            personRepository.lagrePerson(person)
            personRepository.lagreFremtidigHendelse(fremtidigStansVedtak)

            personRepository.hentHendelserSomSkalAktiveres().size shouldBe 0
        }

    @Test
    fun `hentHendelserSomSkalAktiveres henter ikke vedtakHendelse for fremtidig stans med sluttTidspunkt i fremtid`() =
        withMigratedDb {
            val person = Person(ident)

            val fremtidigStansVedtak =
                VedtakHendelse.medFremtidigStans(
                    korrelasjonsId = UUIDv7.newUuid(),
                    ident = ident,
                    startTidspunkt = LocalDate.now().atStartOfDay(),
                    sluttTidspunkt = LocalDateTime.now().plusDays(10),
                    referanseId = UUIDv7.newUuid().toString(),
                    utfall = false,
                    behandlingskjedeId = "behandlingskjedeId",
                )

            personRepository.lagrePerson(person)
            personRepository.lagreFremtidigHendelse(fremtidigStansVedtak)

            personRepository.hentHendelserSomSkalAktiveres().size shouldBe 0
        }

    @Test
    fun `hentHendelserSomSkalAktiveres henter ikke vedtakHendelse for fremtidig stans når bare startTidspunkt er i fortid`() =
        withMigratedDb {
            val person = Person(ident)

            val fremtidigStansVedtak =
                VedtakHendelse.medFremtidigStans(
                    korrelasjonsId = UUIDv7.newUuid(),
                    ident = ident,
                    startTidspunkt = LocalDateTime.now().minusDays(1),
                    sluttTidspunkt = LocalDateTime.now().plusDays(10),
                    referanseId = UUIDv7.newUuid().toString(),
                    utfall = false,
                    behandlingskjedeId = "behandlingskjedeId",
                )

            personRepository.lagrePerson(person)
            personRepository.lagreFremtidigHendelse(fremtidigStansVedtak)

            personRepository.hentHendelserSomSkalAktiveres().size shouldBe 0
        }

    @Test
    fun `hentHendelserSomSkalAktiveres henter vedtakHendelser når startTidspunkt er i fortid og vedtak ikke gjelder fremtidig stans`() =
        withMigratedDb {
            val person = Person(ident)

            val fremtidigStansVedtak =
                VedtakHendelse.medFremtidigStart(
                    korrelasjonsId = UUIDv7.newUuid(),
                    ident = ident,
                    startTidspunkt = LocalDate.now().atStartOfDay(),
                    sluttTidspunkt = LocalDateTime.now().plusDays(10),
                    referanseId = UUIDv7.newUuid().toString(),
                    utfall = false,
                    behandlingskjedeId = "behandlingskjedeId",
                )

            personRepository.lagrePerson(person)
            personRepository.lagreFremtidigHendelse(fremtidigStansVedtak)

            personRepository.hentHendelserSomSkalAktiveres().size shouldBe 1
        }

    @Test
    fun `hentHendelserSomSkalAktiveres sorterer på sluttTidspunkt for vedtakhendelse med fremtidig stans`() =
        withMigratedDb {
            val person = Person(ident)
            val førsteDato = LocalDate.now().minusDays(3).atStartOfDay()
            val andreDato = LocalDate.now().minusDays(2).atStartOfDay()
            val tredjeDato = LocalDate.now().minusDays(1).atStartOfDay()

            val eldsteVedtak =
                VedtakHendelse.medFremtidigStart(
                    korrelasjonsId = UUIDv7.newUuid(),
                    ident = ident,
                    startTidspunkt = førsteDato,
                    referanseId = UUIDv7.newUuid().toString(),
                    utfall = true,
                    behandlingskjedeId = "behandlingskjedeId",
                )

            val midtersteVedtak =
                VedtakHendelse.medFremtidigStans(
                    korrelasjonsId = UUIDv7.newUuid(),
                    ident = ident,
                    startTidspunkt = førsteDato.minusDays(10),
                    sluttTidspunkt = andreDato,
                    referanseId = UUIDv7.newUuid().toString(),
                    utfall = false,
                    behandlingskjedeId = "behandlingskjedeId",
                )

            val nyesteVedtak =
                VedtakHendelse.medFremtidigStart(
                    korrelasjonsId = UUIDv7.newUuid(),
                    ident = ident,
                    startTidspunkt = tredjeDato,
                    referanseId = UUIDv7.newUuid().toString(),
                    utfall = true,
                    behandlingskjedeId = "behandlingskjedeId",
                )

            personRepository.lagrePerson(person)
            personRepository.lagreFremtidigHendelse(midtersteVedtak)
            personRepository.lagreFremtidigHendelse(nyesteVedtak)
            personRepository.lagreFremtidigHendelse(eldsteVedtak)

            with(personRepository.hentHendelserSomSkalAktiveres().map { it.referanseId }) {
                size shouldBe 3
                get(0) shouldBe eldsteVedtak.referanseId
                get(1) shouldBe midtersteVedtak.referanseId
                get(2) shouldBe nyesteVedtak.referanseId
            }
        }

    @Test
    fun `hentHendelserSomSkalAktiveres sorterer fremtidig stanshendelse før fremtidig start ved lik dato`() =
        withMigratedDb {
            val person = Person(ident)
            val fellesEffektivDato = LocalDate.now().minusDays(1).atStartOfDay()

            val fremtidigStansVedtak =
                VedtakHendelse.medFremtidigStans(
                    korrelasjonsId = UUIDv7.newUuid(),
                    ident = ident,
                    startTidspunkt = fellesEffektivDato.minusDays(10),
                    sluttTidspunkt = fellesEffektivDato,
                    referanseId = UUIDv7.newUuid().toString(),
                    utfall = false,
                    behandlingskjedeId = "behandlingskjedeId",
                )

            val vedtakMedStartTidspunkt =
                VedtakHendelse.medFremtidigStart(
                    korrelasjonsId = UUIDv7.newUuid(),
                    ident = ident,
                    startTidspunkt = fellesEffektivDato,
                    referanseId = UUIDv7.newUuid().toString(),
                    utfall = true,
                    behandlingskjedeId = "behandlingskjedeId",
                )

            personRepository.lagrePerson(person)
            personRepository.lagreFremtidigHendelse(vedtakMedStartTidspunkt)
            personRepository.lagreFremtidigHendelse(fremtidigStansVedtak)

            with(personRepository.hentHendelserSomSkalAktiveres().map { it.referanseId }) {
                size shouldBe 2
                first() shouldBe fremtidigStansVedtak.referanseId
                last() shouldBe vedtakMedStartTidspunkt.referanseId
            }
        }

    @Test
    fun `hentHendelserSomSkalAktiveres sorterer på ident`() =
        withMigratedDb {
            val ident2 = "12345678902"
            val person1 = Person(ident)
            val person2 = Person(ident2)

            val hendelseForFørsteIdent =
                VedtakHendelse.medFremtidigStans(
                    korrelasjonsId = UUIDv7.newUuid(),
                    ident = ident,
                    startTidspunkt = LocalDateTime.now().minusDays(10),
                    sluttTidspunkt = LocalDateTime.now().minusDays(1),
                    referanseId = UUIDv7.newUuid().toString(),
                    utfall = false,
                    behandlingskjedeId = "behandlingskjedeId",
                )

            val hendelseForAndreIdent =
                VedtakHendelse.medFremtidigStart(
                    korrelasjonsId = UUIDv7.newUuid(),
                    ident = ident2,
                    startTidspunkt = LocalDateTime.now().minusDays(10),
                    referanseId = UUIDv7.newUuid().toString(),
                    utfall = true,
                    behandlingskjedeId = "behandlingskjedeId",
                )

            personRepository.lagrePerson(person1)
            personRepository.lagrePerson(person2)
            personRepository.lagreFremtidigHendelse(hendelseForAndreIdent)
            personRepository.lagreFremtidigHendelse(hendelseForFørsteIdent)

            with(personRepository.hentHendelserSomSkalAktiveres().map { it.ident }) {
                size shouldBe 2
                first() shouldBe ident
                last() shouldBe ident2
            }
        }

    @Test
    fun `hendelser henter ut riktig fristBrutt-verdi`() {
        withMigratedDb {
            val person =
                Person(ident).apply {
                    this.hendelser.add(meldegruppeHendelse(harMeldtSeg = false))
                    this.hendelser.add(meldegruppeHendelse(meldegruppeKode = "ARBS", harMeldtSeg = true))
                }
            personRepository.lagrePerson(person)

            with(personRepository.hentPerson(ident)!!) {
                hendelser.size shouldBe 2
                (hendelser.first() as DagpengerMeldegruppeHendelse).harMeldtSeg shouldBe false
                (hendelser.last() as AnnenMeldegruppeHendelse).harMeldtSeg shouldBe true
            }
        }
    }

    @Test
    fun `kan håndtere lagrede hendelser uten fristBrutt`() =
        withMigratedDb {
            val person = Person(ident)
            personRepository.lagrePerson(person)
            val hendelse = meldegruppeHendelse(meldegruppeKode = "ARBS")

            sessionOf(dataSource).use { session ->
                val personId =
                    session.run(
                        queryOf("select id from personregister_person where ident = ?", ident).map { it.int("id") }.asSingle,
                    )
                session.transaction { tx ->
                    tx.run(
                        queryOf(
                            """
                INSERT INTO personregister_hendelse (korrelasjons_id, person_id, dato, start_dato, slutt_dato, kilde,referanse_id, type, extra) 
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                """,
                            hendelse.korrelasjonsId,
                            personId,
                            hendelse.motattTidspunkt,
                            tidspunkt.plusSeconds(1),
                            tidspunkt.plusSeconds(2),
                            hendelse.kilde.name,
                            hendelse.referanseId,
                            hendelse::class.simpleName,
                            defaultObjectMapper.writeValueAsString(
                                MeldegruppeExtra(
                                    meldegruppeKode = "ARBS",
                                ),
                            ),
                        ).asUpdate,
                    )
                }
            }

            val personMedHendelse = personRepository.hentPerson(ident)

            with(personMedHendelse!!) {
                hendelser.size shouldBe 1
                hendelser.first().javaClass shouldBe AnnenMeldegruppeHendelse::class.java
                (hendelser.first() as AnnenMeldegruppeHendelse).harMeldtSeg shouldBe true
            }
        }

    @Test
    fun `lagrer ikke ny status dersom den er samme som nåværende status`() {
        withMigratedDb {
            val person = testPerson(status = IKKE_DAGPENGERBRUKER)
            personRepository.lagrePerson(person)

            personRepository.hentPerson(ident)?.apply {
                status shouldBe IKKE_DAGPENGERBRUKER
                statusHistorikk.getAll() shouldHaveSize 1
            }

            person.setStatus(DAGPENGERBRUKER)
            personRepository.oppdaterPerson(person)

            personRepository.hentPerson(ident)?.apply {
                status shouldBe DAGPENGERBRUKER
                statusHistorikk.getAll() shouldHaveSize 2
            }

            person.setStatus(DAGPENGERBRUKER)
            personRepository.oppdaterPerson(person.copy(versjon = person.versjon + 1))

            personRepository.hentPerson(ident)?.apply {
                status shouldBe DAGPENGERBRUKER
                statusHistorikk.getAll() shouldHaveSize 2
            }
        }
    }

    @Test
    fun `kan oppdatere arbeidssøkerperiode med avsluttet-dato`() =
        withMigratedDb {
            val person =
                testPerson(
                    hendelser = mutableListOf(søknadHendelse()),
                    arbeidssøkerperiode = mutableListOf(opprettArbeidssøkerperiode()),
                )
            personRepository.lagrePerson(person)

            val nyPeriode = person.arbeidssøkerperioder.gjeldende!!.copy(sluttTidspunkt = tidspunkt.plusSeconds(1))
            person.arbeidssøkerperioder.add(nyPeriode)
            personRepository.oppdaterPerson(person)

            personRepository.hentPerson(ident)?.apply {
                arbeidssøkerperioder shouldHaveSize 1
                arbeidssøkerperioder.first().sluttTidspunkt shouldNotBe null
            }
        }

    @Test
    fun `lagre arbeidssøkerperiode og oppdatere person oppdaterer ikke sist_endret timestamp`() {
        withMigratedDb {
            val person =
                testPerson(
                    hendelser = mutableListOf(søknadHendelse()),
                    arbeidssøkerperiode = mutableListOf(opprettArbeidssøkerperiode()),
                )
            personRepository.lagrePerson(person)

            val originalTimestamp =
                sessionOf(dataSource).use { session ->
                    session.run(
                        queryOf(
                            "SELECT sist_endret FROM arbeidssoker WHERE periode_id = ?",
                            person.arbeidssøkerperioder.first().periodeId,
                        ).map { it.localDateTime("sist_endret") }.asSingle,
                    )
                }

            val nyHendelse = meldegruppeHendelse()
            person.hendelser.add(nyHendelse)
            personRepository.oppdaterPerson(person)

            val oppdatertTimestamp =
                sessionOf(dataSource).use { session ->
                    session.run(
                        queryOf(
                            "SELECT sist_endret FROM arbeidssoker WHERE periode_id = ?",
                            person.arbeidssøkerperioder.first().periodeId,
                        ).map { it.localDateTime("sist_endret") }.asSingle,
                    )
                }

            originalTimestamp shouldBe oppdatertTimestamp

            person.arbeidssøkerperioder.add(person.arbeidssøkerperioder.gjeldende!!.copy(sluttTidspunkt = tidspunkt.plusSeconds(1)))
            personRepository.oppdaterPerson(person.copy(versjon = person.versjon + 1))

            val avsluttetTimestamp =
                sessionOf(dataSource).use { session ->
                    session.run(
                        queryOf(
                            "SELECT sist_endret FROM arbeidssoker WHERE periode_id = ?",
                            person.arbeidssøkerperioder.first().periodeId,
                        ).map { it.localDateTime("sist_endret") }.asSingle,
                    )
                }
            avsluttetTimestamp shouldBe after(originalTimestamp!!)
        }
    }

    @Test
    fun `kan lagre og hente arbeidssøkerperiode med årsakTilUtmelding`() =
        withMigratedDb {
            val person =
                testPerson(
                    hendelser = mutableListOf(søknadHendelse()),
                    arbeidssøkerperiode = mutableListOf(opprettArbeidssøkerperiode()),
                )
            personRepository.lagrePerson(person)

            personRepository.lagreÅrsakTilUtmelding(
                periodeId = person.arbeidssøkerperioder.gjeldende!!.periodeId,
                ident = person.ident,
                årsak = ÅrsakTilUtmelding.UTMELDT_PÅ_MELDEKORT,
            )

            val årsakTilUtmelding =
                personRepository
                    .hentPerson(ident)
                    ?.arbeidssøkerperioder
                    ?.gjeldende
                    ?.årsakTilUtmelding

            årsakTilUtmelding shouldBe ÅrsakTilUtmelding.UTMELDT_PÅ_MELDEKORT
        }

    @Test
    fun `hentÅrsakTilUtmelding returnerer årsak når den er satt`() =
        withMigratedDb {
            val arbeidssøkerperiode = opprettArbeidssøkerperiode(true)
            val person =
                testPerson(
                    hendelser = mutableListOf(søknadHendelse()),
                    arbeidssøkerperiode = mutableListOf(arbeidssøkerperiode),
                )
            personRepository.lagrePerson(person)

            val periodeId = arbeidssøkerperiode.periodeId
            personRepository.lagreÅrsakTilUtmelding(
                periodeId = periodeId,
                ident = person.ident,
                årsak = ÅrsakTilUtmelding.UTMELDT_PÅ_MELDEKORT,
            )

            val (årsakTilUtmelding, datoForUtmelding) = personRepository.hentUtmeldinginfo(periodeId, person.ident)!!

            årsakTilUtmelding shouldBe ÅrsakTilUtmelding.UTMELDT_PÅ_MELDEKORT
            datoForUtmelding shouldBe tidspunkt.toLocalDate().plusDays(10)
        }

    @Test
    fun `hentÅrsakTilUtmelding returnerer årsak og sist_endret hvis avsluttet er null`() =
        withMigratedDb {
            val arbeidssøkerperiode = opprettArbeidssøkerperiode()
            val person =
                testPerson(
                    hendelser = mutableListOf(søknadHendelse()),
                    arbeidssøkerperiode = mutableListOf(arbeidssøkerperiode),
                )
            personRepository.lagrePerson(person)

            val periodeId = arbeidssøkerperiode.periodeId
            personRepository.lagreÅrsakTilUtmelding(
                periodeId = periodeId,
                ident = person.ident,
                årsak = ÅrsakTilUtmelding.UTMELDT_PÅ_MELDEKORT,
            )

            val (årsakTilUtmelding, datoForUtmelding) = personRepository.hentUtmeldinginfo(periodeId, person.ident)!!

            årsakTilUtmelding shouldBe ÅrsakTilUtmelding.UTMELDT_PÅ_MELDEKORT
            datoForUtmelding shouldBe LocalDate.now()
        }

    @Test
    fun `hentÅrsakTilUtmelding returnerer null når årsak ikke er satt`() =
        withMigratedDb {
            val person =
                testPerson(
                    hendelser = mutableListOf(søknadHendelse()),
                    arbeidssøkerperiode = mutableListOf(opprettArbeidssøkerperiode()),
                )
            personRepository.lagrePerson(person)

            val periodeId = person.arbeidssøkerperioder.gjeldende!!.periodeId

            val årsak = personRepository.hentUtmeldinginfo(periodeId, person.ident)

            årsak shouldBe null
        }

    @Test
    fun `hentÅrsakTilUtmelding returnerer null når periode ikke finnes`() =
        withMigratedDb {
            val person =
                testPerson(
                    hendelser = mutableListOf(søknadHendelse()),
                    arbeidssøkerperiode = mutableListOf(opprettArbeidssøkerperiode()),
                )
            personRepository.lagrePerson(person)

            val ukjentPeriodeId = UUIDv7.newUuid()

            val årsak = personRepository.hentUtmeldinginfo(ukjentPeriodeId, person.ident)

            årsak shouldBe null
        }

    @Test
    fun `kan oppdatere persons ansvarlig system`() {
        withMigratedDb {
            val person = testPerson()
            person.setAnsvarligSystem(AnsvarligSystem.ARENA)
            personRepository.lagrePerson(person)

            personRepository.hentPerson(ident)?.apply {
                ansvarligSystem shouldBe AnsvarligSystem.ARENA
            }

            person.setAnsvarligSystem(AnsvarligSystem.DP)
            personRepository.oppdaterPerson(person)

            personRepository.hentPerson(ident)?.apply {
                ansvarligSystem shouldBe AnsvarligSystem.DP
            }
        }
    }

    @Test
    fun `kan oppdatere persons vedtak`() {
        withMigratedDb {
            val person = testPerson()
            personRepository.lagrePerson(person)

            personRepository.hentPerson(ident)?.apply {
                harRettTilDp shouldBe false
            }

            person.setHarRettTilDp(true)
            personRepository.oppdaterPerson(person)

            personRepository.hentPerson(ident)?.apply {
                harRettTilDp shouldBe true
            }
        }
    }

    @Test
    fun `kan hente personId ved bruk av ident og ident ved bruk av personId`() {
        withMigratedDb {
            val person = testPerson()
            personRepository.lagrePerson(person)

            val personId = personRepository.hentPersonId(ident)
            personId shouldBe 1L

            personRepository.hentIdent(1L) shouldBe ident
        }
    }

    @Test
    fun `kan lagre grenseverdier for datoer`() {
        withMigratedDb {
            val person =
                testPerson(
                    hendelser = mutableListOf(vedtakHendelse(fraOgMed = LocalDate.MIN, tilOgMed = LocalDate.MAX)),
                )
            personRepository.lagrePerson(person)
            val rehydrertPerson = personRepository.hentPerson(ident)
            rehydrertPerson.shouldNotBeNull()
            rehydrertPerson.hendelser.shouldNotBeEmpty()
            rehydrertPerson.hendelser.first().also {
                (it is VedtakHendelse) shouldBe true
                val vedtakHendelse = it as VedtakHendelse
                vedtakHendelse.startTidspunkt shouldBe LocalDateTime.MIN
                vedtakHendelse.sluttTidspunkt shouldBe LocalDateTime.MAX
            }
        }
    }

    @Test
    fun `hentPerson gitt personId returnerer forventet person hvis personen eksisterer`() {
        withMigratedDb {
            val person = testPerson()
            personRepository.lagrePerson(person)

            val personFraDatabase = personRepository.hentPerson(personRepository.hentPersonId(person.ident) ?: 0)

            personFraDatabase?.ident shouldBe person.ident
        }
    }

    @Test
    fun `hentPerson gitt personId returnerer null hvis personen ikke eksisterer`() {
        withMigratedDb {
            personRepository.hentPerson(10) shouldBe null
        }
    }

    private fun testPerson(
        hendelser: MutableList<Hendelse> = mutableListOf(),
        arbeidssøkerperiode: MutableList<Arbeidssøkerperiode> = mutableListOf(),
        status: Status = IKKE_DAGPENGERBRUKER,
    ) = Person(
        ident = ident,
        statusHistorikk = statusHistorikk(mapOf(tidspunkt to status)),
        arbeidssøkerperioder = arbeidssøkerperiode,
    ).apply { this.hendelser.addAll(hendelser) }

    private fun vedtakHendelse(
        fraOgMed: LocalDate = LocalDate.now(),
        tilOgMed: LocalDate? = null,
        harRett: Boolean = false,
        korrelasjonsId: UUID = UUIDv7.newUuid(),
    ) = VedtakHendelse(
        korrelasjonsId = korrelasjonsId,
        ident = ident,
        motattTidspunkt = tidspunkt,
        startTidspunkt = fraOgMed.atStartOfDay(),
        referanseId = UUIDv7.newUuid().toString(),
        sluttTidspunkt = tilOgMed?.atStartOfDay(),
        utfall = harRett,
        behandlingskjedeId = UUIDv7.newUuid().toString(),
    )

    private fun søknadHendelse() =
        SøknadHendelse(
            korrelasjonsId = UUIDv7.newUuid(),
            ident = "12345678901",
            referanseId = UUIDv7.newUuid().toString(),
            motattTidspunkt = tidspunkt,
            startTidspunkt = tidspunkt.plusSeconds(1),
        )

    private fun opprettArbeidssøkerperiode(avsluttet: Boolean? = false) =
        Arbeidssøkerperiode(
            ident = "12345678901",
            periodeId = UUIDv7.newUuid(),
            startTidspunkt = tidspunkt.plusSeconds(1),
            sluttTidspunkt = if (avsluttet == true) tidspunkt.plusDays(10) else null,
            overtattBekreftelse = false,
        )

    private fun statusHistorikk(historikk: Map<LocalDateTime, Status>) =
        TemporalCollection<Status>().apply {
            historikk.forEach { (dato, status) -> put(dato, status) }
        }

    private fun meldegruppeHendelse(
        referanseId: String = UUIDv7.newUuid().toString(),
        meldegruppeKode: String = "DAGP",
        harMeldtSeg: Boolean = false,
        korrelasjonsId: UUID = UUIDv7.newUuid(),
    ) = if (meldegruppeKode == "DAGP") {
        DagpengerMeldegruppeHendelse(
            korrelasjonsId = korrelasjonsId,
            ident = "12345678901",
            referanseId = referanseId,
            motattTidspunkt = tidspunkt,
            startTidspunkt = tidspunkt.plusSeconds(1),
            sluttTidspunkt = null,
            meldegruppeKode = meldegruppeKode,
            harMeldtSeg = harMeldtSeg,
        )
    } else {
        AnnenMeldegruppeHendelse(
            korrelasjonsId = korrelasjonsId,
            ident = "12345678901",
            referanseId = referanseId,
            motattTidspunkt = tidspunkt,
            startTidspunkt = tidspunkt.plusSeconds(1),
            sluttTidspunkt = null,
            meldegruppeKode = meldegruppeKode,
            harMeldtSeg = harMeldtSeg,
        )
    }

    private fun meldepliktHendelse(
        ident: String,
        referanseId: String = UUIDv7.newUuid().toString(),
        harMeldtSeg: Boolean = false,
        korrelasjonsId: UUID = UUIDv7.newUuid(),
    ) = MeldepliktHendelse(
        korrelasjonsId = korrelasjonsId,
        ident = ident,
        referanseId = referanseId,
        motattTidspunkt = tidspunkt,
        startTidspunkt = tidspunkt.plusSeconds(1),
        sluttTidspunkt = null,
        statusMeldeplikt = true,
        harMeldtSeg = harMeldtSeg,
    )
}
