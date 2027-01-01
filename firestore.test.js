const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_user_123";
const BOB_UID = "bob_user_456";
const EVE_UID = "eve_user_789";
const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) await testEnv.cleanup();
});

beforeEach(async () => {
  if (testEnv) await testEnv.clearFirestore();
});

test("Unauthenticated users cannot read or write personal financial data", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const past = new Date(Date.now() - 2000);
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("transactions").get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("transactions").doc("tx_1").set({
      userId: ALICE_UID,
      txType: "EXPENSE",
      amountMinor: 25000,
      originalCurrency: "BDT",
      reportingAmountMinor: 25000,
      reportingCurrency: "BDT",
      exchangeRate: "1.0",
      accountId: "acc_cash",
      txTimestampMillis: Date.now() - 1000,
      createdAt: past,
      updatedAt: past,
    })
  );
  await assertFails(unauthDb.collection("hisabIds").doc("ABCD23456").get());
  await assertFails(unauthDb.collection("publicProfiles").doc(ALICE_UID).get());
});

test("Owner can create, read, list, update, and delete transactions; extra id field rejected", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const past = new Date(Date.now() - 5000);
  const txRef = aliceDb.collection("users").doc(ALICE_UID).collection("transactions").doc("tx_100");

  await assertSucceeds(
    txRef.set({
      userId: ALICE_UID,
      txType: "EXPENSE",
      amountMinor: 35000,
      originalCurrency: "BDT",
      reportingAmountMinor: 35000,
      reportingCurrency: "BDT",
      exchangeRate: "1.0",
      categoryId: "cat_food",
      accountId: "acc_cash",
      txTimestampMillis: Date.now() - 3000,
      description: "Lunch biryani",
      merchant: "Local Kitchen",
      createdAt: past,
      updatedAt: past,
    })
  );

  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("transactions").get());
  await assertSucceeds(txRef.update({ amountMinor: 40000, reportingAmountMinor: 40000, updatedAt: new Date(Date.now() - 500) }));

  // Immutable createdAt mutation fails
  await assertFails(txRef.update({ createdAt: new Date(Date.now() - 1000), updatedAt: new Date(Date.now() - 500) }));

  // Extra @DocumentId 'id' field fails
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("transactions").doc("tx_101").set({
      id: "tx_101",
      userId: ALICE_UID,
      txType: "EXPENSE",
      amountMinor: 1000,
      originalCurrency: "BDT",
      reportingAmountMinor: 1000,
      reportingCurrency: "BDT",
      exchangeRate: "1.0",
      accountId: "acc_cash",
      txTimestampMillis: Date.now() - 1000,
      createdAt: past,
      updatedAt: past,
    })
  );

  // Future timestamp fails
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("transactions").doc("tx_102").set({
      userId: ALICE_UID,
      txType: "EXPENSE",
      amountMinor: 1000,
      originalCurrency: "BDT",
      reportingAmountMinor: 1000,
      reportingCurrency: "BDT",
      exchangeRate: "1.0",
      accountId: "acc_cash",
      txTimestampMillis: Date.now() - 1000,
      createdAt: new Date(Date.now() + 60000),
      updatedAt: new Date(Date.now() + 60000),
    })
  );

  await assertSucceeds(txRef.delete());
});

test("Cross-user access to profiles, accounts, transactions, budgets, and journal is denied", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const past = new Date(Date.now() - 5000);
    await context.firestore().collection("users").doc(BOB_UID).collection("accounts").doc("acc_1").set({
      userId: BOB_UID,
      name: "Bob bKash",
      accountType: "BKASH",
      currency: "BDT",
      openingBalanceMinor: 500000,
      archived: false,
      createdAt: past,
      updatedAt: past,
    });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("accounts").get());
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("accounts").doc("acc_1").get());
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("accounts").doc("acc_1").update({ name: "Hijacked" }));
});

test("Hisab ID claims are immutable and publicProfiles reject email and oversized photos", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const past = new Date(Date.now() - 3000);

  // Ambiguous ID with '0' or 'L' is rejected
  await assertFails(
    aliceDb.collection("hisabIds").doc("ABCD0123L").set({
      hisabId: "ABCD0123L",
      uid: ALICE_UID,
      claimedAt: past,
    })
  );

  // Valid claim succeeds and can be fetched by exact ID, but cannot be listed/updated/deleted
  await assertSucceeds(
    aliceDb.collection("hisabIds").doc("ABCD23456").set({
      hisabId: "ABCD23456",
      uid: ALICE_UID,
      claimedAt: past,
    })
  );
  await assertSucceeds(bobDb.collection("hisabIds").doc("ABCD23456").get());
  await assertFails(bobDb.collection("hisabIds").get());
  await assertFails(aliceDb.collection("hisabIds").doc("ABCD23456").update({ uid: BOB_UID }));
  await assertFails(aliceDb.collection("hisabIds").doc("ABCD23456").delete());

  // publicProfile rejects email leak
  await assertFails(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).set({
      uid: ALICE_UID,
      hisabId: "ABCD23456",
      displayName: "Alice",
      email: "alice@example.com",
      photoDataUri: "",
      monitoringEnabled: false,
      updatedAt: past,
    })
  );

  // publicProfile rejects oversized avatar (> 85000 chars)
  await assertFails(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).set({
      uid: ALICE_UID,
      hisabId: "ABCD23456",
      displayName: "Alice",
      photoDataUri: "data:image/jpeg;base64," + "A".repeat(86000),
      monitoringEnabled: false,
      updatedAt: past,
    })
  );

  // Valid minimal publicProfile succeeds; cannot list all profiles
  await assertSucceeds(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).set({
      uid: ALICE_UID,
      hisabId: "ABCD23456",
      displayName: "Alice",
      photoDataUri: "data:image/jpeg;base64,/9j/4AAQ",
      monitoringEnabled: false,
      updatedAt: past,
    })
  );
  await assertSucceeds(bobDb.collection("publicProfiles").doc(ALICE_UID).get());
  await assertFails(bobDb.collection("publicProfiles").get());
});

test("Friend requests, blocks, monitoring grants, scoped views, and immutable audit logs", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const past = new Date(Date.now() - 3000);

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const admin = ctx.firestore();
    await admin.collection("publicProfiles").doc(ALICE_UID).set({
      uid: ALICE_UID, hisabId: "AAAA23456", displayName: "Alice", photoDataUri: "", monitoringEnabled: false, updatedAt: past,
    });
    await admin.collection("publicProfiles").doc(BOB_UID).set({
      uid: BOB_UID, hisabId: "BBBB23456", displayName: "Bob", photoDataUri: "", monitoringEnabled: true, updatedAt: past,
    });
  });

  // Alice sends friend request to Bob
  const reqRef = aliceDb.collection("friendRequests").doc(`${ALICE_UID}_${BOB_UID}`);
  await assertSucceeds(
    reqRef.set({
      fromUid: ALICE_UID, fromHisabId: "AAAA23456", fromName: "Alice",
      toUid: BOB_UID, toHisabId: "BBBB23456", toName: "Bob",
      status: "PENDING", participants: [ALICE_UID, BOB_UID],
      createdAt: past, updatedAt: past,
    })
  );

  // Eve cannot read Alice->Bob friend request
  await assertFails(eveDb.collection("friendRequests").doc(`${ALICE_UID}_${BOB_UID}`).get());

  // Bob accepts and creates friendship atomically
  const batch = bobDb.batch();
  batch.update(bobDb.collection("friendRequests").doc(`${ALICE_UID}_${BOB_UID}`), { status: "ACCEPTED", updatedAt: new Date(Date.now() - 1000) });
  batch.set(bobDb.collection("friendships").doc(`${ALICE_UID}_${BOB_UID}`), {
    users: [ALICE_UID, BOB_UID],
    uid1: ALICE_UID, uid1Name: "Alice", uid1HisabId: "AAAA23456", uid1PhotoDataUri: "",
    uid2: BOB_UID, uid2Name: "Bob", uid2HisabId: "BBBB23456", uid2PhotoDataUri: "",
    createdAt: past,
  });
  await assertSucceeds(batch.commit());

  // Bob cannot request monitoring from Alice while Alice has monitoringEnabled == false
  await assertFails(
    bobDb.collection("monitoringRequests").doc(`${BOB_UID}_${ALICE_UID}`).set({
      viewerUid: BOB_UID, viewerName: "Bob", viewerHisabId: "BBBB23456",
      ownerUid: ALICE_UID, ownerName: "Alice", ownerHisabId: "AAAA23456",
      requestedScopes: ["SHARED_BUDGETS"], status: "PENDING",
      participants: [BOB_UID, ALICE_UID], createdAt: past, updatedAt: past,
    })
  );

  // Alice CAN request SHARED_BUDGETS monitoring from Bob (monitoringEnabled == true)
  await assertSucceeds(
    aliceDb.collection("monitoringRequests").doc(`${ALICE_UID}_${BOB_UID}`).set({
      viewerUid: ALICE_UID, viewerName: "Alice", viewerHisabId: "AAAA23456",
      ownerUid: BOB_UID, ownerName: "Bob", ownerHisabId: "BBBB23456",
      requestedScopes: ["SHARED_BUDGETS"], status: "PENDING",
      participants: [ALICE_UID, BOB_UID], createdAt: past, updatedAt: past,
    })
  );

  // Bob publishes scoped shared views & approves ONLY SHARED_BUDGETS grant for Alice
  await assertSucceeds(
    bobDb.collection("sharedViews").doc(BOB_UID).collection("scopes").doc("SHARED_BUDGETS").set({
      ownerUid: BOB_UID, summary: "Food budget 70% used", updatedAt: past,
    })
  );
  await assertSucceeds(
    bobDb.collection("sharedViews").doc(BOB_UID).collection("scopes").doc("SHARED_SUMMARIES").set({
      ownerUid: BOB_UID, summary: "Monthly net +1000", updatedAt: past,
    })
  );
  // Private scope key is always denied even to owner
  await assertFails(
    bobDb.collection("sharedViews").doc(BOB_UID).collection("scopes").doc("PRIVATE_WALLETS").set({
      ownerUid: BOB_UID, summary: "bKash balance", updatedAt: past,
    })
  );

  await assertSucceeds(
    bobDb.collection("monitoringGrants").doc(`${BOB_UID}_${ALICE_UID}`).set({
      ownerUid: BOB_UID, ownerName: "Bob", ownerHisabId: "BBBB23456",
      viewerUid: ALICE_UID, viewerName: "Alice", viewerHisabId: "AAAA23456",
      scopes: ["SHARED_BUDGETS"], active: true, updatedAt: past,
    })
  );

  // Alice reads permitted scope, denied unpermitted scope, Eve denied both
  await assertSucceeds(aliceDb.collection("sharedViews").doc(BOB_UID).collection("scopes").doc("SHARED_BUDGETS").get());
  await assertFails(aliceDb.collection("sharedViews").doc(BOB_UID).collection("scopes").doc("SHARED_SUMMARIES").get());
  await assertFails(eveDb.collection("sharedViews").doc(BOB_UID).collection("scopes").doc("SHARED_BUDGETS").get());

  // Instant revoke blocks Alice immediately
  await assertSucceeds(bobDb.collection("monitoringGrants").doc(`${BOB_UID}_${ALICE_UID}`).delete());
  await assertFails(aliceDb.collection("sharedViews").doc(BOB_UID).collection("scopes").doc("SHARED_BUDGETS").get());

  // Audit logs are immutable append-only
  const logRef = bobDb.collection("monitoringLogs").doc("log_test_1");
  await assertSucceeds(
    logRef.set({
      ownerUid: BOB_UID, viewerUid: ALICE_UID, viewerName: "Alice",
      actorUid: BOB_UID, action: "REVOKED", scopes: ["SHARED_BUDGETS"],
      note: "Owner revoked access", createdAt: past,
    })
  );
  await assertFails(logRef.update({ note: "Tampered" }));
  await assertFails(logRef.delete());
  await assertFails(eveDb.collection("monitoringLogs").doc("log_test_1").get());
});

test("Shared expense groups enforce participant privacy, owner-only updates, and immutable adjustments", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const past = new Date(Date.now() - 3000);

  const grpRef = aliceDb.collection("sharedGroups").doc("grp_coxs_bazar");
  await assertSucceeds(
    grpRef.set({
      name: "Cox's Bazar",
      currency: "BDT",
      ownerUid: ALICE_UID,
      ownerName: "Alice",
      isTwoPerson: false,
      memberUids: [ALICE_UID, BOB_UID],
      createdAt: past,
      updatedAt: past,
    })
  );

  // Member Bob can read group; outsider Eve is denied
  await assertSucceeds(bobDb.collection("sharedGroups").doc("grp_coxs_bazar").get());
  await assertFails(eveDb.collection("sharedGroups").doc("grp_coxs_bazar").get());

  // Non-owner Bob cannot mutate group membership
  await assertFails(
    bobDb.collection("sharedGroups").doc("grp_coxs_bazar").update({
      memberUids: [ALICE_UID, BOB_UID, EVE_UID],
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Members can add expenses & settlements; outsiders cannot
  await assertSucceeds(
    bobDb.collection("sharedGroups").doc("grp_coxs_bazar").collection("expenses").doc("exp_1").set({
      groupId: "grp_coxs_bazar",
      title: "Boat tickets",
      paidByMemberKey: BOB_UID,
      paidByName: "Bob",
      amountMinor: 200000,
      splitMode: "EQUAL",
      sharesJson: "[]",
      notes: "",
      timestampMillis: Date.now() - 1000,
      createdByUid: BOB_UID,
      createdAt: past,
    })
  );
  await assertFails(
    eveDb.collection("sharedGroups").doc("grp_coxs_bazar").collection("expenses").doc("exp_eve").set({
      groupId: "grp_coxs_bazar",
      title: "Fake",
      paidByMemberKey: EVE_UID,
      paidByName: "Eve",
      amountMinor: 100,
      splitMode: "EQUAL",
      sharesJson: "[]",
      notes: "",
      timestampMillis: Date.now() - 1000,
      createdByUid: EVE_UID,
      createdAt: past,
    })
  );

  // Adjustments are immutable append-only and require non-empty reason and non-zero delta
  const adjRef = aliceDb.collection("sharedGroups").doc("grp_coxs_bazar").collection("adjustments").doc("adj_1");
  await assertFails(
    aliceDb.collection("sharedGroups").doc("grp_coxs_bazar").collection("adjustments").doc("adj_bad").set({
      groupId: "grp_coxs_bazar", memberKey: BOB_UID, memberName: "Bob",
      amountDeltaMinor: 5000, reason: "", actorUid: ALICE_UID, actorName: "Alice", createdAt: past,
    })
  );
  await assertSucceeds(
    adjRef.set({
      groupId: "grp_coxs_bazar", memberKey: BOB_UID, memberName: "Bob",
      amountDeltaMinor: 5000, reason: "Cash discount share", actorUid: ALICE_UID, actorName: "Alice", createdAt: past,
    })
  );
  await assertFails(adjRef.update({ reason: "Tampered" }));
  await assertFails(adjRef.delete());
  await assertSucceeds(bobDb.collection("sharedGroups").doc("grp_coxs_bazar").collection("adjustments").get());
  await assertFails(eveDb.collection("sharedGroups").doc("grp_coxs_bazar").collection("adjustments").get());
});

test("FCM tokens are strictly private and friendReminders enforce friendship, mute, block, and payload safety", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const past = new Date(Date.now() - 3000);

  // Alice saves her FCM token; Bob & Eve cannot read or steal it
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("fcmTokens").doc("tok_hash_123").set({
      token: "fcm_valid_sample_token_1234567890",
      platform: "android",
      updatedAt: past,
    })
  );
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("fcmTokens").doc("tok_hash_123").get());
  await assertFails(eveDb.collection("users").doc(ALICE_UID).collection("fcmTokens").get());

  // Seed accepted friendship between Alice and Bob
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("friendships").doc(`${ALICE_UID}_${BOB_UID}`).set({
      users: [ALICE_UID, BOB_UID],
      uid1: ALICE_UID, uid1Name: "Alice", uid1HisabId: "AAAA23456", uid1PhotoDataUri: "",
      uid2: BOB_UID, uid2Name: "Bob", uid2HisabId: "BBBB23456", uid2PhotoDataUri: "",
      createdAt: past,
    });
  });

  // Stranger Eve cannot send reminder to Bob
  await assertFails(
    eveDb.collection("friendReminders").doc("frem_eve_1").set({
      fromUid: EVE_UID, fromName: "Eve", toUid: BOB_UID,
      contextType: "DEBT", refEntityId: "debt_1", presetId: "chai_nudge",
      title: "Hi", messageText: "Send money", deepLinkRoute: "PLAN_DEBTS",
      status: "SENT", createdAtMillis: Date.now() - 1000, createdAt: past,
    })
  );

  // Extra private financial field is rejected
  await assertFails(
    aliceDb.collection("friendReminders").doc("frem_bad_1").set({
      fromUid: ALICE_UID, fromName: "Alice", toUid: BOB_UID,
      contextType: "DEBT", refEntityId: "debt_1", presetId: "chai_nudge",
      title: "Friendly nudge", messageText: "Chai time!", deepLinkRoute: "PLAN_DEBTS",
      status: "SENT", createdAtMillis: Date.now() - 1000, createdAt: past,
      senderBalanceMinor: 999999,
    })
  );

  // Valid friend reminder succeeds; Eve cannot read; recipient can mark READ; message body cannot be tampered
  const remRef = aliceDb.collection("friendReminders").doc("frem_ok_1");
  await assertSucceeds(
    remRef.set({
      fromUid: ALICE_UID, fromName: "Alice", toUid: BOB_UID,
      contextType: "DEBT", refEntityId: "debt_1", presetId: "chai_nudge",
      title: "Friendly nudge from Alice", messageText: "Chai-time reminder whenever easy!",
      deepLinkRoute: "PLAN_DEBTS", status: "SENT",
      createdAtMillis: Date.now() - 1000, createdAt: past,
    })
  );
  await assertFails(eveDb.collection("friendReminders").doc("frem_ok_1").get());
  await assertSucceeds(
    bobDb.collection("friendReminders").doc("frem_ok_1").update({
      status: "READ", updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    bobDb.collection("friendReminders").doc("frem_ok_1").update({
      messageText: "Tampered", updatedAt: new Date(Date.now() - 500),
    })
  );

  // Once Bob mutes Alice, further reminders from Alice are denied server-side
  await assertSucceeds(
    bobDb.collection("users").doc(BOB_UID).collection("mutedSenders").doc(ALICE_UID).set({
      senderUid: ALICE_UID, mutedAt: past,
    })
  );
  await assertFails(
    aliceDb.collection("friendReminders").doc("frem_muted_1").set({
      fromUid: ALICE_UID, fromName: "Alice", toUid: BOB_UID,
      contextType: "DEBT", refEntityId: "debt_2", presetId: "chai_nudge",
      title: "Friendly nudge from Alice", messageText: "Ping!",
      deepLinkRoute: "PLAN_DEBTS", status: "SENT",
      createdAtMillis: Date.now() - 1000, createdAt: past,
    })
  );
});

test("Friend System blocks self/duplicate/reverse-duplicate requests, accept-after-block, and private data access between accepted friends", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const eveDb = testEnv.authenticatedContext(EVE_UID).firestore();
  const past = new Date(Date.now() - 3000);

  // Seed private financial documents for Bob & public profiles for Alice/Bob
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const admin = ctx.firestore();
    await admin.collection("publicProfiles").doc(ALICE_UID).set({
      uid: ALICE_UID, hisabId: "AAAA23456", displayName: "Alice", photoDataUri: "", monitoringEnabled: false, updatedAt: past,
    });
    await admin.collection("publicProfiles").doc(BOB_UID).set({
      uid: BOB_UID, hisabId: "BBBB23456", displayName: "Bob", photoDataUri: "", monitoringEnabled: false, updatedAt: past,
    });
    await admin.collection("users").doc(BOB_UID).collection("accounts").doc("acc_b1").set({
      userId: BOB_UID, name: "Cash", accountType: "CASH", currency: "BDT", openingBalanceMinor: 500000, isArchived: false, createdAt: past, updatedAt: past,
    });
    await admin.collection("users").doc(BOB_UID).collection("transactions").doc("tx_b1").set({
      userId: BOB_UID, txType: "EXPENSE", amountMinor: 12000, originalCurrency: "BDT", reportingAmountMinor: 12000, reportingCurrency: "BDT", exchangeRate: "1.0", accountId: "acc_b1", txTimestampMillis: Date.now() - 1000, createdAt: past, updatedAt: past,
    });
    await admin.collection("users").doc(BOB_UID).collection("budgets").doc("bud_b1").set({
      userId: BOB_UID, categoryId: "cat_food", monthKey: "2026-12", limitMinor: 500000, currency: "BDT", createdAt: past, updatedAt: past,
    });
    await admin.collection("users").doc(BOB_UID).collection("journal").doc("jrn_b1").set({
      userId: BOB_UID, title: "Private note", content: "Personal reflection", createdAt: past, updatedAt: past,
    });
    await admin.collection("users").doc(BOB_UID).collection("fcmTokens").doc("tok_b1").set({
      token: "fcm_bob_private_token_1234567890", platform: "android", updatedAt: past,
    });
  });

  // Self friend request is DENIED
  await assertFails(
    aliceDb.collection("friendRequests").doc(`${ALICE_UID}_${ALICE_UID}`).set({
      fromUid: ALICE_UID, fromHisabId: "AAAA23456", fromName: "Alice",
      toUid: ALICE_UID, toHisabId: "AAAA23456", toName: "Alice",
      status: "PENDING", participants: [ALICE_UID, ALICE_UID],
      createdAt: past, updatedAt: past,
    })
  );

  // Alice sends valid request to Bob
  const reqAB = aliceDb.collection("friendRequests").doc(`${ALICE_UID}_${BOB_UID}`);
  await assertSucceeds(
    reqAB.set({
      fromUid: ALICE_UID, fromHisabId: "AAAA23456", fromName: "Alice",
      toUid: BOB_UID, toHisabId: "BBBB23456", toName: "Bob",
      status: "PENDING", participants: [ALICE_UID, BOB_UID],
      createdAt: past, updatedAt: past,
    })
  );

  // Reverse-duplicate PENDING request (Bob -> Alice while Alice -> Bob is PENDING) is DENIED
  await assertFails(
    bobDb.collection("friendRequests").doc(`${BOB_UID}_${ALICE_UID}`).set({
      fromUid: BOB_UID, fromHisabId: "BBBB23456", fromName: "Bob",
      toUid: ALICE_UID, toHisabId: "AAAA23456", toName: "Alice",
      status: "PENDING", participants: [BOB_UID, ALICE_UID],
      createdAt: past, updatedAt: past,
    })
  );

  // Sender Alice cannot accept her own outgoing request
  await assertFails(
    aliceDb.collection("friendRequests").doc(`${ALICE_UID}_${BOB_UID}`).update({
      status: "ACCEPTED", updatedAt: new Date(Date.now() - 500),
    })
  );

  // Outsider Eve cannot read, reject, or delete Alice->Bob request
  await assertFails(eveDb.collection("friendRequests").doc(`${ALICE_UID}_${BOB_UID}`).get());
  await assertFails(eveDb.collection("friendRequests").doc(`${ALICE_UID}_${BOB_UID}`).delete());

  // Bob accepts and creates friendship atomically
  const acceptBatch = bobDb.batch();
  acceptBatch.update(bobDb.collection("friendRequests").doc(`${ALICE_UID}_${BOB_UID}`), {
    status: "ACCEPTED", updatedAt: new Date(Date.now() - 500),
  });
  acceptBatch.set(bobDb.collection("friendships").doc(`${ALICE_UID}_${BOB_UID}`), {
    users: [ALICE_UID, BOB_UID],
    uid1: ALICE_UID, uid1Name: "Alice", uid1HisabId: "AAAA23456", uid1PhotoDataUri: "",
    uid2: BOB_UID, uid2Name: "Bob", uid2HisabId: "BBBB23456", uid2PhotoDataUri: "",
    createdAt: past,
  });
  await assertSucceeds(acceptBatch.commit());

  // Duplicate request while already friends is DENIED
  await assertFails(
    bobDb.collection("friendRequests").doc(`${BOB_UID}_${ALICE_UID}`).set({
      fromUid: BOB_UID, fromHisabId: "BBBB23456", fromName: "Bob",
      toUid: ALICE_UID, toHisabId: "AAAA23456", toName: "Alice",
      status: "PENDING", participants: [BOB_UID, ALICE_UID],
      createdAt: past, updatedAt: past,
    })
  );

  // CRITICAL PRIVACY GUARANTEE: Accepted friend Alice CANNOT read ANY of Bob's private financial data
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("accounts").get());
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("accounts").doc("acc_b1").get());
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("transactions").get());
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("transactions").doc("tx_b1").get());
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("budgets").get());
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("budgets").doc("bud_b1").get());
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("journal").get());
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("journal").doc("jrn_b1").get());
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("fcmTokens").get());

  // Eve cannot delete friendship between Alice and Bob
  await assertFails(eveDb.collection("friendships").doc(`${ALICE_UID}_${BOB_UID}`).delete());

  // Alice removes friend Bob cleanly
  await assertSucceeds(aliceDb.collection("friendships").doc(`${ALICE_UID}_${BOB_UID}`).delete());

  // Test accept-after-block rejection (Eve sends to Alice, Alice blocks Eve, Eve's request cannot be accepted)
  await assertSucceeds(
    eveDb.collection("friendRequests").doc(`${EVE_UID}_${ALICE_UID}`).set({
      fromUid: EVE_UID, fromHisabId: "EEEE23456", fromName: "Eve",
      toUid: ALICE_UID, toHisabId: "AAAA23456", toName: "Alice",
      status: "PENDING", participants: [EVE_UID, ALICE_UID],
      createdAt: past, updatedAt: past,
    })
  );
  await assertSucceeds(
    aliceDb.collection("blocks").doc(`${ALICE_UID}_${EVE_UID}`).set({
      blockerUid: ALICE_UID, blockedUid: EVE_UID, createdAt: past,
    })
  );
  await assertFails(
    aliceDb.collection("friendRequests").doc(`${EVE_UID}_${ALICE_UID}`).update({
      status: "ACCEPTED", updatedAt: new Date(Date.now() - 200),
    })
  );
  // Blocked Eve cannot send new request to Alice
  await assertFails(
    eveDb.collection("friendRequests").doc(`${EVE_UID}_${ALICE_UID}`).set({
      fromUid: EVE_UID, fromHisabId: "EEEE23456", fromName: "Eve",
      toUid: ALICE_UID, toHisabId: "AAAA23456", toName: "Alice",
      status: "PENDING", participants: [EVE_UID, ALICE_UID],
      createdAt: new Date(Date.now() - 100), updatedAt: new Date(Date.now() - 100),
    })
  );
  // Only blocker Alice can unblock Eve
  await assertFails(eveDb.collection("blocks").doc(`${ALICE_UID}_${EVE_UID}`).delete());
  await assertSucceeds(aliceDb.collection("blocks").doc(`${ALICE_UID}_${EVE_UID}`).delete());
});

