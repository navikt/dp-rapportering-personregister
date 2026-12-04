package no.nav.dagpenger.rapportering.personregister.mediator.db

import no.nav.dagpenger.rapportering.personregister.modell.Kildesystem
import no.nav.dagpenger.rapportering.personregister.modell.Person
import no.nav.dagpenger.rapportering.personregister.modell.Status
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.AnnenMeldegruppeHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.DagpengerMeldegruppeHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.Hendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.MeldepliktHendelse
import no.nav.dagpenger.rapportering.personregister.modell.hendelser.VedtakHendelse
import no.nav.dagpenger.rapportering.personregister.modell.overtattBekreftelse
import no.nav.dagpenger.rapportering.personregister.modell.utils.erIFortid
import java.time.LocalDate
import java.util.UUID

class PersonRepositoryInMemory : PersonRepository {
    private val personList = mutableMapOf<String, Person>()
    private val personList2 = mutableListOf<Person>()
    private val fremtidigeHendelser = mutableListOf<Hendelse>()
    private val vedtakListe = mutableMapOf<String, Boolean>()

    override fun hentPerson(ident: String): Person? = personList[ident]?.apply { this.setHarRettTilDp(vedtakListe[ident] ?: false) }

    override fun hentPerson(personId: Long): Person? =
        personList[hentIdent(personId)]?.apply { this.setHarRettTilDp(vedtakListe[ident] ?: false) }

    override fun finnesPerson(ident: String): Boolean = personList.containsKey(ident)

    override fun lagrePerson(person: Person) {
        personList[person.ident] = person
        personList2.add(person)
        vedtakListe[person.ident] = person.harRettTilDp
    }

    override fun oppdaterPerson(person: Person) {
        val nyPerson = person.deepCopy(versjon = person.versjon + 1)
        nyPerson.setAnsvarligSystem(person.ansvarligSystem)
        nyPerson.setHarRettTilDp(person.harRettTilDp)
        personList[person.ident] = nyPerson
        vedtakListe[person.ident] = nyPerson.harRettTilDp
    }

    override fun oppdaterIdent(
        person: Person,
        nyIdent: String,
    ) {
        val funnetPerson =
            personList[person.ident]
                ?: throw IllegalArgumentException("Person med ident ${person.ident} finnes ikke")
        personList.remove(funnetPerson.ident)
        vedtakListe.remove(funnetPerson.ident)
        personList[nyIdent] = funnetPerson.copy(ident = nyIdent)
        vedtakListe[nyIdent] = funnetPerson.harRettTilDp
    }

    override fun hentAntallPersoner(): Int = personList.size

    override fun hentAntallHendelser(): Int = personList.values.sumOf { it.hendelser.size }

    override fun hentAntallFremtidigeHendelser(): Int = fremtidigeHendelser.size

    override fun hentAntallDagpengebrukere(): Int = personList.values.filter { it.status == Status.DAGPENGERBRUKER }.size

    override fun hentAntallOvetagelser(): Int = personList.values.filter { it.overtattBekreftelse }.size

    override fun lagreFremtidigHendelse(hendelse: Hendelse) {
        fremtidigeHendelser.add(hendelse)
    }

    override fun hentHendelserSomSkalAktiveres(): List<Hendelse> =
        fremtidigeHendelser.filter {
            when (it) {
                is MeldepliktHendelse -> it.startTidspunkt.erIFortid()
                is DagpengerMeldegruppeHendelse -> it.startTidspunkt.erIFortid()
                is AnnenMeldegruppeHendelse -> it.startTidspunkt.erIFortid()
                else -> false
            }
        }

    override fun slettFremtidigHendelse(referanseId: String) {
        fremtidigeHendelser.find { it.referanseId == referanseId }?.let {
            fremtidigeHendelser.remove(it)
        }
    }

    override fun slettFremtidigeArenaHendelser(ident: String): Int {
        val antall = fremtidigeHendelser.count { it.kilde == Kildesystem.Arena && it.ident == ident }
        fremtidigeHendelser.removeIf { it.kilde == Kildesystem.Arena && it.ident == ident }
        return antall
    }

    override fun slettFremtidigeVedtakHendelser(
        ident: String,
        behandlingskjedeId: String,
    ): Int {
        val predicate: (Any) -> Boolean = {
            it is VedtakHendelse &&
                it.ident == ident &&
                (it.behandlingskjedeId == behandlingskjedeId || it.behandlingskjedeId == null)
        }
        val antall = fremtidigeHendelser.count(predicate)
        fremtidigeHendelser.removeIf(predicate)
        return antall
    }

    override fun hentPersonerMedDagpenger(): List<String> =
        personList.values.filter { it.status == Status.DAGPENGERBRUKER }.map { it.ident }

    override fun hentPersonerMedDagpengerUtenArbeidssokerperiode(): List<String> =
        personList.values
            .filter {
                it.status == Status.DAGPENGERBRUKER && it.arbeidssøkerperioder.isEmpty()
            }.map { it.ident }

    override fun hentPersonerSomKanSlettes(): List<String> =
        personList.values
            .filter { person ->
                person.status == Status.IKKE_DAGPENGERBRUKER && fremtidigeHendelser.find { it.ident == person.ident } == null
            }.map { it.ident }

    override fun slettPerson(ident: String) {
        personList.remove(ident)
    }

    override fun hentPersonMedPeriodeId(periodeId: UUID): Person? =
        personList.values.find { person ->
            person.arbeidssøkerperioder.any { it.periodeId == periodeId }
        }

    override fun hentAlleIdenter(): List<String> = personList2.map { it.ident }

    override fun hentIdenterMedAvvik(): List<String> = emptyList()

    override fun hentPersonId(ident: String): Long = 0

    override fun hentIdent(personId: Long): String? = null

    override fun hentUtmeldinginfo(
        periodeId: UUID,
        ident: String,
    ): ArbeidssøkerperiodeUtmeldingInfo? =
        personList[ident]?.arbeidssøkerperioder?.find { it.periodeId == periodeId }?.let {
            it.årsakTilUtmelding?.let { årsak ->
                ArbeidssøkerperiodeUtmeldingInfo(
                    årsakTilUtmelding = årsak,
                    datoForUtmelding = LocalDate.now(),
                )
            }
        }

    private fun Person.deepCopy(versjon: Int) =
        Person(
            ident = this.ident,
            statusHistorikk = this.statusHistorikk,
            arbeidssøkerperioder = this.arbeidssøkerperioder,
            versjon = versjon,
        ).also { nyPerson ->
            nyPerson.setMeldegruppe(this.meldegruppe)
            nyPerson.setMeldeplikt(this.meldeplikt)
            nyPerson.hendelser.addAll(this.hendelser)
        }
}
