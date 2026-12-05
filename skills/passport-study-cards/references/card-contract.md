[简体中文](card-contract.zh_CN.md) · **English**

# Study card contract

Each deck has a concise title, a learning objective, four to six cards and source records with stable numeric IDs. Each card contains a title, one takeaway, two short points and at least one valid source ID. Keep a question as the last card and its answer in the supporting points.

Lead with a concrete answer to the learning request and give every card a distinct purpose. Resolve acronym ambiguity with the surrounding domain and prefer sources that directly cover the named entity. Keep verified starting sources for hard-to-find topics in `source-seeds.json`. When evidence is too thin, return an insufficient-evidence result. During generation each citation must include a short excerpt that the app can find in the cited document. The reader sees only cited sources.

Use plain text for prose and Unicode for short equations. Use a structured fraction where appropriate. A table has two to five columns and up to four comparison rows. Four or five columns use a 304 × 232 landscape card; other cards use a 216 × 232 portrait content area. Keep table cells short. Split an explanation into separate cards if a cell needs a sentence. Insert only a relevant attributed image available from a source, or use a short diagram. Keep Passport reading screens focused on the card content and give text solid strokes. The phone provides full titles and source URLs.

The service validates the model output before returning it. When changing these rules, test a normal deck, one challenging layout and verification of references. Keep model-specific adaptation outside the deck schema. A model swap must still provide source arrays and the same card fields.
