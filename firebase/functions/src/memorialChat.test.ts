import assert from "node:assert/strict";
import { buildMemorialSystemPrompt } from "./memorialChat";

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

testPromptKeepsDiaryPrivateAndMemorialVoice();
console.log("memorialChat.test.ts: ok");
