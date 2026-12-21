// Run with node --test tests/messages.test.js. No browser or test dependencies required.
const assert = require("node:assert/strict");
const fs = require("node:fs");
const vm = require("node:vm");
const test = require("node:test");
const html = fs.readFileSync("app/src/main/assets/web/index.html", "utf8");
const source = html.split("<script>")[1].split("</script>")[0];
new vm.Script(source); // Include startup code in the syntax check.

test("chat navigation, isolation, order, refresh and clearing", async () => {
  const body = { querySelectorAll: () => [] };
  const storage = new Map();
  const items = [
    ["com.whatsapp", "WhatsApp", "Raju", "First", 10],
    ["com.whatsapp", "WhatsApp", "Ravi", "Separate", 15],
    ["com.instagram.android", "Instagram", "Raju", "Instagram only", 20],
    ["com.snapchat.android", "Snapchat", "Raju", "Snap only", 30],
    ["com.whatsapp", "WhatsApp", "Raju", "Second", 40],
    ["other.package", "WhatsApp", "Raju", "Separate package", 50],
  ].map(([pkg, app, title, text, time]) => ({pkg, app, title, text, time}));
  const ui = vm.createContext({
    state: {currentSection: "messages"}, pageNumber: 0,
    document: {getElementById: () => body},
    byId: id => ({classList: {contains: name => name === "hidden"}}),
    request: async () => ({items: items.slice()}),
    confirm: () => true,
    localStorage: {
      getItem: k => storage.get(k),
      setItem: (k, v) => storage.set(k, v),
      removeItem: k => storage.delete(k),
    }
  });
  vm.runInContext(source.slice(source.indexOf("    let msgCache"), source.indexOf("    function openFolder")) +
    source.slice(source.indexOf("    function handleBack"), source.indexOf("    function fmtSize")), ui);
  await ui.loadMessages();
  assert.equal((body.innerHTML.match(/data-app=/g) || []).length, 4);
  for (const {pkg, title: sender, text} of items.slice(2, 4)) {
    ui.openMsgApp(pkg);
    ui.openMsgChat(pkg, sender);
    assert.ok(body.innerHTML.includes(text));
    assert.doesNotMatch(body.innerHTML, /First|Second/);
    ui.handleBack();
    ui.handleBack();
  }
  ui.openMsgApp("com.whatsapp");
  assert.equal(body.innerHTML.match(/data-sender="Raju"/g).length, 1);
  assert.match(body.innerHTML, /data-sender="Ravi"/);
  ui.openMsgChat("com.whatsapp", "Raju");
  assert.match(body.innerHTML, /First[\s\S]*Second/);
  assert.doesNotMatch(body.innerHTML, /Separate|Snap only|Instagram only/);
  items.push({...items[0], text: "<new>", time: 60});
  await ui.loadMessages(true);
  assert.match(body.innerHTML, /&lt;new&gt;/);
  assert.equal(ui.handleBack(), true);
  assert.match(body.innerHTML, /3 msgs/);
  ui.handleBack();
  assert.match(body.innerHTML, /data-app="com.whatsapp"[\s\S]*?1 unread/);
  await ui.clearMessages();
  assert.match(body.innerHTML, /No previews/);
  assert.equal(storage.size, 0);
});
