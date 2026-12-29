package fr.makoff.music.utils

/**
 * French notes of the few releases that were published with English commit titles.
 * Later releases are written in French at the source, in nouveautes/: do not add any here.
 */
internal object FrenchReleaseNotes {
    private const val HEADING = "## Modifications de cette version"
    private val changes = Regex("${Regex.escape(HEADING)}.*?(?=\\nSources :|\\n<details>|$)", RegexOption.DOT_MATCHES_ALL)

    fun translate(tagName: String, body: String): String {
        val notes = notesByTag[tagName] ?: return body
        val section = notes.joinToString("\n", prefix = "$HEADING\n\n", postfix = "\n") { "- $it" }
        return changes.replace(body) { section }
    }

    private val notesByTag = mapOf(
        "v13.7.0.182" to listOf(
            "Lecteur : vidéo plus grande et lecteur centré quand le téléphone est déplié.",
            "Lecteur : le bouton Vidéo est désactivé pour les titres qui n’ont qu’une pochette fixe.",
        ),
        "v13.7.0.181" to listOf(
            "Lecture : les titres réservés aux plus de 18 ans se lancent avec le compte connecté.",
            "Synchronisation : l’application et le compte YouTube Music restent identiques, suppressions comprises, même après une session expirée.",
            "Accueil : les catégories réagissent de nouveau après un retour par l’onglet Accueil.",
        ),
        "v13.7.0.177" to listOf(
            "Accueil : une catégorie est sélectionnée dès qu’on la touche.",
            "Accueil : le titre touché est bien celui qui se lance, même dans une section chargée en faisant défiler.",
            "Lecteur : affichage plus grand une fois déplié, et menu aux couleurs du thème de l’application.",
            "Fluidité : le lecteur et la bibliothèque ne redessinent que ce qui change.",
        ),
        "v13.7.0.174" to listOf(
            "Accueil : mode aléatoire pour les titres lancés depuis l’accueil.",
            "Téléchargements : fin des téléchargements sans fin pour les titres retirés de YouTube, avec un message clair.",
            "Affichage : deux ou trois éléments par ligne, au choix, avec le bouton de disposition.",
        ),
        "v13.7.0.171" to listOf(
            "Lecture : les titres explicites démarrent plus vite et l’application reste réactive au toucher.",
        ),
        "v13.7.0.170" to listOf(
            "Téléchargements : les titres seuls sont regroupés dans un même album.",
            "Téléchargements : un bouton range les titres déjà téléchargés, fichiers Opus compris.",
        ),
        "v13.7.0.169" to listOf(
            "Addons : effets de qualité sonore et SponsorBlock.",
            "Téléphone pliant : deux volets une fois déplié, et passage plié/déplié sans interruption.",
            "Reconnaissance musicale : identification plus rapide et plus fiable.",
        ),
        "v13.7.0.158" to listOf(
            "Batterie : les connexions sont libérées et les relevés suspendus quand l’écran est éteint.",
            "Podcasts : la position de lecture est correctement enregistrée à la fermeture.",
        ),
    )
}
