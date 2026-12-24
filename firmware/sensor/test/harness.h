// 兩塊板子的電腦測試共用的小工具：CHECK、TEST、讀測試向量、執行全部測試
#pragma once
#include <stdio.h>
#include <stdlib.h>
#include <string>
#include <utility>
#include <vector>

static int failures = 0, checks = 0;
#define CHECK(c) do { checks++; if (!(c)) { failures++; printf("  失敗 %s:%d  %s\n", __FILE__, __LINE__, #c); } } while (0)
#define TEST(name) static void name(); static Reg reg_##name(#name, name); static void name()
struct Reg { Reg(const char* n, void (*f)()) { all().push_back({n, f}); }
  static std::vector<std::pair<const char*, void (*)()>>& all() { static std::vector<std::pair<const char*, void (*)()>> v; return v; } };

static std::string vectorDir;
static std::vector<uint8_t> load(const std::string& name) {
  std::vector<uint8_t> v;
  FILE* f = fopen((vectorDir + "/" + name).c_str(), "rb");
  if (!f) { printf("  找不到測試向量 %s/%s\n", vectorDir.c_str(), name.c_str()); failures++; return v; }
  for (int c; (c = fgetc(f)) != EOF;) v.push_back((uint8_t)c);
  fclose(f);
  return v;
}

int main(int argc, char** argv) {
  vectorDir = argc > 1 ? argv[1] : "../../../protocol/vectors";
  int bad = 0;
  for (auto& t : Reg::all()) {
    int f = failures;
    t.second();
    printf("%s %s\n", failures == f ? "通過" : "失敗", t.first);
    bad += failures != f;
  }
  printf("%d 項測試，%d 項失敗（%d 次檢查）\n", (int)Reg::all().size(), bad, checks);
  return bad != 0;
}
