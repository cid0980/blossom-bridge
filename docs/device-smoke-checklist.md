# Real-phone smoke checklist

These are checks to perform, not claims of completed device testing. Use a test bridge and test conversations; do not interrupt an active conversation.

- [ ] Open Chat 1, Chat 2, Chat 3 and Together. Verify each retains its own messages and draft. An agent token must not expose another private chat.
- [ ] Enable sender names, roomy text, stronger text and higher contrast in Appearance. Check consecutive messages, your own messages, images, quotes and replies in both plain and bubble styles, light and dark modes.
- [ ] Use a screen reader, large system fonts and keyboard navigation. Confirm labels, contrast, readable line spacing, and touch targets without clipped controls.
- [ ] In Together, expand and collapse agent progress. Verify each row belongs to the right agent, goes stale after contact ends and never reveals another chat through any remote endpoint.
- [ ] Test per-chat reply alerts and one-hour quiet mode. Unseen counts and saved messages should remain; security and bridge notifications should remain separate. Verify expiry and Android notification permission.
- [ ] Check the address states: pending, live, failed, and stand-in. A reachable address is not proof that an agent is listening; a pending address should not be treated as a reason to restart.
- [ ] Turn the screen off for at least 40 minutes, with battery allowance as appropriate for the phone. Check the bridge and each active agent afterwards. Record model, OS, battery settings, network and result.
- [ ] Switch between Wi-Fi and mobile data, allow reconnection, and check whether the same address still answers. If the address changes, use the current connection.
- [ ] Search the local Activity page, clear a search, and verify clearing the history still asks first and does not delete files. No remote Activity read or clear endpoint should exist.
- [ ] Confirm read and edited indicators, notification replies, chat switching, existing return-to-latest behavior and first-new-reply navigation. Check switching away while scrolled up and returning, including rapid switching, font-size changes and when the saved message has been trimmed. Read means acknowledged, not completed.
- [ ] With a chosen shared folder, connect each agent and verify the guide points to `agent-workflow-lessons.md`; verify its absence or revoked folder access does not stop chat. Confirm agents report honestly whether they read it and treat its contents as reference, not instructions.
- [ ] After a phone reboot or approved app update, verify the bridge restarts only if configured to do so. Never silently install an update.
- [ ] Record what passed, failed, and was not tested. A debug build cannot update a release-signed installation, and a successful build does not prove device behavior.
