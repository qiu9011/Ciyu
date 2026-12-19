// 离线演示。导入并启用后，搜索任意关键词，筛选「Ciyu-Demo · 插件」。
function searchSongs(request) {
  return [{
    id: "demo", title: request.keyword, artist: "青屿", album: "雨声练习曲",
    duration: 6000, fields: { track_number: "1" }, internal: { variant: "rain" }
  }];
}
function getLyrics(request) {
  if (request.song.internal.variant !== "rain") return [];
  return [{
    type: "structured",
    original: [[500, 2600, [[500, 1450, "屋檐"], [1450, 2600, "落雨"]]], [3000, 5600, "滴进小小的池塘"]],
    translated: [[500, 2600, "Rain falls from the eaves"], [3000, 5600, "Into a little pond"]]
  }];
}

