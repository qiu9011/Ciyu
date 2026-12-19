(() => {
  const host = (op, ...args) => JSON.parse(__call(JSON.stringify([op, ...args])))[0];
  const bind = names => Object.fromEntries(names.split(" ").map(name => [name, (...args) => host(name, ...args)]));
  const http = {
    get: (url, options) => host("http",url,null,options,false),
    post: (url, body, options) => host("http",url,String(body ?? ""),options,false),
    getBytes: (url, options) => host("http",url,null,options,true),
    postBytesResponse: (url, body, options) => host("http",url,String(body ?? ""),options,true)
  };
  http.getText = (url,options) => __call(JSON.stringify(["text",url,null,options,false]));
  http.postText = (url,body,options) => __call(JSON.stringify(["text",url,String(body ?? ""),options,false]));
  const noop = () => {};
  globalThis.console = {log:noop, info:noop, warn:noop, error:noop, debug:noop};
  globalThis.Platform = {
    http, log: console,
    app:{getUserAgent:() => "Ciyu/0.3 (Android)"},
    runtime:{getInfo:() => ({apiVersion:5,platform:"android",engine:"quickjs-ng"})},
    cache:bind("get set remove"),
    crypto:bind("md5 aesEcbPkcs5EncryptBase64 aesEcbPkcs5EncryptHex aesEcbPkcs5DecryptBase64ToText"),
    base64:bind("encodeText decodeText decodeUrlText encodeBytes decodeBytes dropBytes"),
    bytes:bind("xorBase64"),
    compression:bind("inflateBase64ToText inflateBytesToText"),
    i18n:{t:(key,...args) => host("local",key).replace(/%(\d+)\$s/g,(_,n)=>args[n-1] ?? "")}
  };
  globalThis.__invoke = (plugin) => {
    const [op, request] = host("request");
    const functions = ["searchSongs","getLyrics","searchCovers"];
    const result = op ? plugin[op](request) : functions.filter(k => typeof plugin[k] === "function");
    Promise.resolve(result).then(value => { globalThis.__output = JSON.stringify(value ?? []); });
  };
})();
