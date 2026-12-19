# Upstream: a delivery receipt for Marmot

The issue to file on `marmot-protocol/marmot` that opens Phase 7 of
[delivery-receipts.md](./delivery-receipts.md). Its D9 holds Giza back from sending an explicit
receipt until the shape is agreed, so that the first White Noise member to receive one does not
see an unsupported payload. This is the proposal that starts that agreement.

Written against Marmot `master` on 2026-12-18 and Giza `c38186f6`. **Not filed.** The spec has
moved from MIPs to surfaces since delivery-receipts.md was written: a new app event kind is
registered in `foundation/registries.md`, and its flow is described in a `features/` document. The
issue asks for that, and offers the pull request.

Decided on 2026-12-18: a receipt never counts as an app-payload witness when a fork is resolved.
The draft proposes this rather than asking it. It also makes the support check a requirement,
because every client has to count witnesses the same way.

Giza's own receipt (delivery-receipts.md, Phase 7) does not wait for this. It has this shape, an
app event sent into the group, with one difference: it **counts** as a witness. Excluding it was
reversed on 2026-12-18, after a build that kept receipts out of MLS behaved worse. So the issue
body's witness exclusion, and the "Decided" paragraph above, no longer describe Giza. They should be
revised before the issue is filed. Giza also answers open question 2 its own way: a member asks with
a `["receipts", "1"]` tag on each message, and a device sends a receipt into a group only while
every other member's latest message asked. Because of that rule, Giza's setting is on by default,
where the issue proposes off.

What Giza would do once a shape is agreed is not part of the issue. In outline: the receiving side
is one more source for `DeliveryEvidence.record`, the sending side needs a class in
`DisappearingMessages.classOf`, and the setting is off by default (D9).

Searches on 2026-12-18 found no earlier Marmot issue on receipts. The nearest NIP work is
`nostr-protocol/nips#1761`, closed: "seen" state for NIP-17 using a bloom filter in a replaceable
event.

---

**Title:** Proposal: delivery receipts as an optional Marmot app event

## Summary

Add an optional app event that a member's client sends to say *"this device has decrypted these
messages"*. It would be batched, cite inner app event ids, be off unless the person turns it on,
never show as a transcript row, and never count as an app-payload witness when a fork is
resolved. It would be defined in a new `features/delivery-receipts.md`, with its kind registered in
`foundation/registries.md` and one exclusion added to `protocol-core/convergence.md`.

We would like to agree on the shape before any client sends one. Under
[application-messages.md](https://github.com/marmot-protocol/marmot/blob/master/foundation/application-messages.md#message-kinds),
a client that doesn't support a kind is free to show it raw. So an unregistered receipt kind
would show up as noise in every other client.

## Why

Today a sender can know two things about a message: that it is still being sent, and that a relay
has it. White Noise gets the second from MDK's publish acknowledgement. Giza adds a third,
*delivered*, which it infers from evidence peers already send: a reply, a reaction, or anything
else whose `e` or `q` tag cites the message's inner id. Those ids exist only inside MLS, so a
reference to one is strong evidence.

The gap is that most messages never get a reply or a reaction. "Delivered" therefore stays rare,
and the absence of it means nothing. People who use other messengers read a single mark as
"not yet arrived". The only fix is for the recipient's client to say so, and that needs a shared
event.

## Strawman shape

An ordinary Marmot app event, with the six members from "Shape", no `sig`, authenticated by the
MLS sender leaf like any other:

```json
{
  "id": "<inner event id>",
  "pubkey": "<account public key of the member whose device has the messages>",
  "created_at": 1700000000,
  "kind": "<to be assigned>",
  "tags": [
    ["e", "<inner id of a delivered app event>"],
    ["e", "<inner id of another>"]
  ],
  "content": ""
}
```

- **It cites inner ids.** Each `e` tag names a Marmot app event id, never an MLS message id or an
  outer kind `445` id. One receipt can cite messages from several senders.
- **Empty `content`.** Everything is in the tags, so the `id` is cheap to recompute.
- **It is bounded.** We suggest at most 100 `e` tags per receipt. Anything over the cap goes in
  the next receipt.

We used `e` rather than a new tag name so that a client already treating citations as evidence
(as Giza does) needs nothing new. If the maintainers prefer a dedicated tag so that receipts
can't be confused with ordinary references, that's fine with us.

## Sending

A client that has receipts turned on:

- sends one only for a **delivered app payload**, in the sense of
  [inbound-processing.md](https://github.com/marmot-protocol/marmot/blob/master/protocol-core/inbound-processing.md#delivered-app-payloads).
  It never sends one for something that decrypted only on a losing branch, or that did not
  decrypt at all. It couldn't anyway, since it wouldn't know the inner id;
- sends one only for **kinds a person sees as a message**: kind `9` (encrypted media included),
  polls (`1068`), and agent items (`1201`). It never sends one for edits (`1009`), reactions,
  group system events (`1210`), receipts themselves, or the protocol kinds `447` to `489`;
- never acknowledges a message from **its own account**, including from sibling devices. The
  device group already covers that;
- **batches**. It waits a short, randomised interval after the first unacknowledged message
  (we suggest 2 to 10 seconds) and sends one receipt per group for everything collected;
- sends **at most one receipt per message per account**. When several of an account's devices
  have the same message, whichever sends first speaks for the account. A sibling that sees that
  receipt drops the ids from its own pending batch.

## Receiving

A receipt is state, not chat. A client:

- does not render it as a transcript row, does not count it as unread, and does not treat it as
  chat-list activity;
- does not send a push notification trigger (kind `446`) for it. Otherwise every receipt would
  wake every member's phone;
- treats a receipt as covering only the ids it cites, and infers nothing about earlier messages;
- ignores a cited id it doesn't know, or holds it for a bounded window the way edits may be held.
  An author nearly always has its own message, so this mostly concerns other members' messages;
- withdraws what a receipt said if the receipt itself turns out to be on a losing branch.

## Cost

In a group of N members, one message can draw N−1 receipts, and each is delivered to N−1 members,
which is roughly N² deliveries per message. Batching turns that into roughly N² per *burst* of
messages rather than per message. Opt-in shrinks N to the members who turned it on. That may
still be too much for large groups. See open question 4.

## Privacy

A receipt tells the whole group, not just the author, roughly when a device came online. MLS has
no unicast, so this can't be avoided once receipts exist. That is why receipts are off by default
and the randomised batching delay blurs the timing. Clients may want the familiar reciprocity
rule (if you don't send receipts, you don't see them), but that's a UI choice and isn't part of
this proposal.

## Interaction with other surfaces

- **Convergence: a receipt is never a witness.** As the spec stands, a receipt would be an MLS
  application message that passes the payload checks, so it would count as an
  [app-payload witness](https://github.com/marmot-protocol/marmot/blob/master/protocol-core/convergence.md#app-payload-witnesses)
  for its branch. We propose excluding it, for three reasons:
  - **Nobody decided anything.** A witness today is a member acting on a branch. A receipt is
    sent automatically by a device that only listened.
  - **It would feed back into itself.** A device sends receipts only for payloads delivered on the
    branch it has already selected. Counting those receipts would turn that device's current
    choice into more votes for it, and the branch that a device happened to pick first would gain
    weight for that reason alone.
  - **Fork outcomes would depend on a privacy setting.** Receipts are opt-in. If they counted,
    members turning them on or off would change which branch wins.

  The exclusion goes in the witness definition: an MLS application message whose app payload is a
  receipt is not an app-payload witness. It still decrypts and passes the payload checks. It just
  doesn't count. A receipt on a losing branch is invalidated like any other payload.

  The exclusion only works if every member applies it. Branch selection has to come out the same
  on every client, and a client that doesn't know the receipt kind would count receipts that
  others don't. So a receipt can be sent only in a group whose members all exclude it, and the
  support check in open question 2 becomes a requirement rather than an option.
- **Message retention.** A receipt is an application message and carries the group's transport
  expiry like any other. A client can keep the derived fact ("account A has message M") and
  delete the event. That fact is deleted along with M.
- **Admin deletion (`4891`).** Receipts for a deleted message are dropped with it.
- **Account sync.** History bundles carry a device's events for a chat. Should they carry
  receipts, so that a newly linked device can show what was delivered? Or are receipts left out,
  as transient state?

## Open questions

1. **The kind number.** We haven't picked one. It should be outside `457` to `489`, which is
   reserved for multi-device work.
2. **Knowing who understands it.** Because of the witness exclusion under "Convergence", a sender
   can send receipts only in a group where every member's client supports them. "Unsupported
   kinds may be ignored" is not enough. What should advertise that support: a leaf-level app
   component, or something lighter (see [#420](https://github.com/marmot-protocol/marmot/issues/420))?
   And what happens when a member without support joins? Our suggestion is that receipts stop
   until that member leaves or upgrades.
3. **Which kinds get acknowledged.** Is the list under "Sending" right, and should it be closed
   or left to each feature document?
4. **Large groups.** Should there be a member count above which clients don't send receipts?
   If so, should that be a fixed number or signed group state?
5. **Read receipts.** We are proposing *delivered* only. Should the event leave room for a later
   `read`, for example with a `["status", "delivered"]` tag, or should read get its own kind if
   it ever comes?
6. **Riding on outgoing messages.** A client that is about to send a kind `9` anyway could carry
   its pending acknowledgements as tags on that message and save a separate event. That is
   cheaper, but it changes kind `9`, and we lean towards a separate kind.

## Where it would live

- `features/delivery-receipts.md`: the flow, the sending and receiving rules, and the
  interactions above;
- one row in `foundation/registries.md`, "Nostr event kinds used by Marmot";
- one line in `foundation/application-messages.md`, "Message kinds";
- the witness exclusion in `protocol-core/convergence.md`, "App-payload witnesses", which is what
  makes support a requirement;
- whatever advertises support (open question 2);
- an entry in `changes.md`.

If you would rather see it as an `ideas/` document first, we can start there instead. We're happy
to write either pull request once there is a direction.

Outside Marmot, Giza would use the same shape as a NIP-17 rumor for one-to-one DMs, so that both
kinds of conversation behave the same. If you think the two should be tied together by a NIP, we
can take that to `nostr-protocol/nips` as well.
