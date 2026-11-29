# What Story information Texting uses

Persona Phone sends a contact-specific context snapshot in the same single request as the outgoing text. It only uses the Story's configured model and routing. No secondary generation, recap, or memory extraction runs.

- The selected Character, NPC dossier or authored Scenario NPC provides their portrayal. The active Persona and authored pair-specific relationship can guide the exchange. Private author notes and general knowledge maps are not sent.
- Recent Scene evidence needs a stable speaker and Persona match, a selected variant, and an eligible order after Wack. Texting can include attributable speech and outward self-actions, not arbitrary prose, narration, other chats or inner monologue.
- Approved Story Memory uses the existing owner, source-variant, lifecycle, branch, Wack and knowledge checks before relevance ranking. Promises and relationship changes require the actual pair. Campaign recollections must pass their existing explicit share and chapter gates. Storyteller-only summaries, private belief/secret records, and unapproved shares are withheld.
- World summaries and active Lorebook entries with the existing tag `phone-public` are deliberately eligible as reader-known context. A Scenario's explicit public description is also eligible. An active Lorebook entry is not automatically public; an unclassified local override is not treated as public. No location or narrative time is inferred from a device clock.
- Historical Regenerate / Continue and Retry do not use today's Story facts or edited character cards as if the contact knew them at the original exchange. If there is no verified historical Story snapshot, only the eligible private-thread sequence is used.
- Context Inspector previews Send, Retry, Regenerate or Continue locally and lists the fitted sections and request order. Input estimates reserve 2,048 output tokens and use the local cached model window where available. Generation Details still shows actual provider-reported usage and cost. Saving selected texts back into Story remains explicit.


**Character voice in a text.** In **Edit Character → Voice & Personality**, **How to text** sets habits such as length, punctuation, emojis, and slang. The editor stores it with the existing card data (including exports); JSON imports may use `how_to_text`, `texting_style`, or `texting_instructions` at the card root or in the supported voice/behavior/writing sections. It goes into its own section for a fresh text via that selected Character, not the Story narration prompt. A Scenario NPC backed by that Character can inherit the same field. Context Inspector shows the fitted value. Retry and older Regenerate/Continue still omit unsnapshotted current card fields, so a newly edited style is best tested with a new outgoing text.

Phone replies may not include stage directions. A model-written opening typing/waiting cue is removed before the reply is saved. The app does not rewrite the remaining message or previously saved or user-edited texts; an all-cue answer is treated as an incomplete reply.

Run `bash qa/verify-elsewhere-test.sh` for the offline test slice. The Phone regressions use synthesized stories, scoped records, and recording providers rather than contacting OpenRouter.
