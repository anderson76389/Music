"""Decide whether a short user-facing text is written in French."""
from __future__ import annotations
import re

_ACCENT = re.compile(r"[àâçéèêëîïôùûüœ]", re.I)
_FRENCH = frozenset(
    "au aucun aucune aux avec ce ces cette chaque dans de des du elle en est et il ils la le les leur mais "
    "ne non nos notre nous ou par pas plus pour que qui sans ses son sont sous sur tous tout toute toutes "
    "un une vers vos votre vous annuler artiste artistes autre autres enregistrer fichier fichiers "
    "fermer jusqu lecteur meilleur meilleure lecture musique ouvrir partager rechercher supprimer titre titres".split()
)
_ENGLISH = frozenset(
    "add after all and are back before by can cannot clear could delete download enable error failed fix for "
    "from has have in into is it keep not of open or remove search settings show song songs stop that the "
    "their this to unknown when with without you your".split()
)


def is_french(text: str) -> bool:
    """Strict on purpose: a text with no French sign at all is refused."""
    # Quoted names, code and placeholders say nothing about the language.
    text = re.sub(r"«[^»]*»|`[^`]*`|%(?:\d+\$)?[\w.]+|https?://\S+", " ", text)
    words = re.findall(r"[^\W\d_]+", text.lower())
    if not words:
        return True
    french = sum(word in _FRENCH or bool(_ACCENT.search(word)) for word in words)
    # One-letter elisions: l’, d’, qu’…
    french += len(re.findall(r"\b(?:[cdjlmnst]|qu)\\?['’]", text.lower()))
    english = sum(word in _ENGLISH for word in words)
    return french > english
