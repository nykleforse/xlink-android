"use strict";

const {after, before, beforeEach, test} = require("node:test");
const {deleteField} = require("firebase/firestore");
const {
  ALICE, BOB, CHARLIE, assertFails, assertSucceeds, createRulesHarness, doc,
  getDoc, serverTimestamp, setDoc, updateDoc, validCall, validTransfer,
} = require("./rules-harness");

let harness;
before(async () => { harness = await createRulesHarness(); });
beforeEach(async () => {
  await harness.environment.clearFirestore();
  await harness.seedBindings();
});
after(async () => { await harness.environment.cleanup(); });

const offer = (generation) => ({
  iceRestartGeneration: generation,
  iceRestartOffer: `new-offer-${generation}`,
  iceRestartAnswer: deleteField(),
  iceRestartAnswerGeneration: deleteField(),
});
const answer = (generation) => ({
  iceRestartAnswerGeneration: generation,
  iceRestartAnswer: `new-answer-${generation}`,
});

for (const kind of ["calls", "transfers"]) {
  test(`${kind}: only opted-in participants exchange the current ICE generation`, async () => {
    const call = kind === "calls";
    const id = "operation";
    const path = `${kind}/${id}`;
    const sender = doc(harness.claimed(ALICE), path);
    const receiver = doc(harness.claimed(BOB), path);
    const outsider = doc(harness.claimed(CHARLIE), path);
    const setup = call ? validCall() : validTransfer(id);
    await assertSucceeds(setDoc(sender, setup));
    await assertFails(updateDoc(sender, {iceOffererReady: true}));
    await assertSucceeds(updateDoc(receiver, call ? {
      state: "answered", answer: "initial-answer", answerMode: "base",
      answerSessionId: setup.sessionId, answeredAt: serverTimestamp(),
    } : {state: "accepted", answer: "initial-answer"}));

    await assertFails(getDoc(outsider));
    await assertFails(updateDoc(outsider, {iceOffererReady: true}));
    await assertFails(updateDoc(receiver, {iceOffererReady: true}));
    await assertFails(updateDoc(sender, {iceAnswererReady: true}));
    await assertFails(updateDoc(receiver, {iceAnswererReady: true}));
    await assertSucceeds(updateDoc(sender, {iceOffererReady: true}));
    await assertFails(updateDoc(sender, offer(1)));
    await assertSucceeds(updateDoc(receiver, {iceAnswererReady: true}));
    await assertFails(updateDoc(sender, {iceOffererReady: false}));
    await assertFails(updateDoc(sender, offer(2)));
    await assertFails(updateDoc(receiver, offer(1)));
    await assertFails(updateDoc(receiver, answer(1)));
    await assertFails(updateDoc(sender, {...offer(1), offer: "changed initial offer"}));
    await assertFails(updateDoc(sender, {...offer(1), iceRestartOffer: ""}));
    await assertSucceeds(updateDoc(sender, offer(1)));
    await assertFails(updateDoc(sender, answer(1)));
    await assertFails(updateDoc(receiver, answer(2)));
    await assertSucceeds(updateDoc(receiver, answer(1)));
    await assertFails(updateDoc(receiver, {...answer(1), iceRestartAnswer: "replace answer"}));
    await assertSucceeds(updateDoc(sender, offer(2)));
    await assertFails(updateDoc(receiver, answer(1)));
    await assertSucceeds(updateDoc(receiver, answer(2)));

    await assertSucceeds(updateDoc(sender, call ? {
      state: "ended", endedBy: ALICE, endedSessionId: setup.sessionId, endedAt: serverTimestamp(),
    } : {state: "done"}));
    await assertFails(updateDoc(sender, offer(3)));
  });
}
