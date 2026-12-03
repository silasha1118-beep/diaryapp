import assert from "node:assert/strict";
import {
  AUTHOR_THREAD_ID,
  buildMemorialSystemPrompt,
  isDiscoverableMemorialStatus,
} from "./memorialChat";

function testPromptKeepsDiaryPrivateAndMemorialVoice() {
  const prompt = buildMemorialSystemPrompt({
    displayName: "阿明",
    diaryExcerpts: "[id: abc]\nbody: secret diary line",
    memoryNotes: ["visitor asked about home → memorial recalled warmth"],
  });
  assert.match(prompt, /memorial presence/i);
  assert.match(prompt, /阿明/);
  assert.match(prompt, /secret diary line/);
  assert.match(prompt, /visitor asked about home/);
  assert.match(prompt, /never receive raw diary/i);
  assert.doesNotMatch(prompt, /living-author Mirror companion for guests/i);
}

function testDiscoverableStatusesIncludeCoolingAndActive() {
  assert.equal(isDiscoverableMemorialStatus("cooling"), true);
  assert.equal(isDiscoverableMemorialStatus("active"), true);
  assert.equal(isDiscoverableMemorialStatus("none"), false);
}

function testAuthorThreadIdIsStableAndNotAUidShape() {
  assert.equal(AUTHOR_THREAD_ID, "__author__");
  assert.doesNotMatch(AUTHOR_THREAD_ID, /^[A-Za-z0-9]{20,}$/);
}

testPromptKeepsDiaryPrivateAndMemorialVoice();
testDiscoverableStatusesIncludeCoolingAndActive();
testAuthorThreadIdIsStableAndNotAUidShape();
console.log("memorialChat.test.ts: ok");
