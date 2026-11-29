# What Story information Texting uses

Persona Phone sends a contact-specific context snapshot in the same single request as the outgoing text. It only uses the Story's configured model and routing. No secondary generation, recap, or memory extraction runs.

- The selected Character, NPC dossier or authored Scenario NPC provides their portrayal. The active Persona and authored pair-specific relationship can guide the exchange. Private author notes and general knowledge maps are not sent.
- Recent Scene evidence needs a stable speaker and Persona match, a selected variant, and an eligible order after Wack. Texting can include attributable speech and outward self-actions, not arbitrary prose, narration, other chats or inner monologue.
- Approved Story Memory uses the existing owner, source-variant, lifecycle, branch, Wack and knowledge checks before relevance ranking. Promises and relationship changes require the actual pair. Campaign recollections must pass their existing explicit share and chapter gates. Storyteller-only summaries, private belief/secret records, and unapproved shares are withheld.
- World summaries and active Lorebook entries with the existing tag `phone-public` are deliberately eligible as reader-known context. A Scenario's explicit public description is also eligible. An active Lorebook entry is not automatically public; an unclassified local override is not treated as public. No location or narrative time is inferred from a device clock.
- Historical Regenerate / Continue and Retry do not use today's Story facts or edited character cards as if the contact knew them at the original exchange. If there is no verified historical Story snapshot, only the eligible private-thread sequence is used.
- Context Inspector previews Send, Retry, Regenerate or Continue locally and lists the fitted sections and request order. Input estimates reserve 2,048 output tokens and use the local cached model window where available. Generation Details still shows actual provider-reported usage and cost. Saving selected texts back into Story remains explicit.

Run `bash qa/verify-elsewhere-test.sh` for the offline test slice. The Phone regressions use synthesized stories, scoped records, and recording providers rather than contacting OpenRouter.
