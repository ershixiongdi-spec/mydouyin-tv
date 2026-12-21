//go:build !android

// tvbridged 把新版 MyDouyin 核心编译成独立的 Linux/ARM 静态进程，
// 让老盒子（Android 4.4）通过 HTTP 走 /api/v1/modes 等接口。
package main

import (
	"encoding/json"
	"fmt"
	"os"
	"time"

	"douyin/internal/core"

	_ "golang.org/x/crypto/x509roots/fallback" // 静态 musl 二进制没有系统根证书，内置一份
)

func main() {
	if len(os.Args) < 3 {
		fmt.Fprintln(os.Stderr, "用法: tvbridged <dataDir> <cacheDir> [configJSON]")
		os.Exit(2)
	}
	dataDir, cacheDir := os.Args[1], os.Args[2]
	var cfg core.Config
	if len(os.Args) > 3 && os.Args[3] != "" {
		if err := json.Unmarshal([]byte(os.Args[3]), &cfg); err != nil {
			emit(map[string]string{"error": "configJson: " + err.Error()})
			os.Exit(1)
		}
	}
	c, err := core.Start(dataDir, cacheDir, cfg)
	if err != nil {
		emit(map[string]string{"error": err.Error()})
		os.Exit(1)
	}
	info := c.Info()
	emit(map[string]string{
		"apiBaseUrl":   info.APIBaseURL,
		"mediaBaseUrl": info.MediaBaseURL,
		"token":        info.Token,
	})
	watchParent()
	select {}
}

// watchParent 让核心跟着宿主 App 一起退：Android 强杀 App 后本进程会被 init 收养，
// 若不自查就会变成孤儿一直占着内存（一台老盒子内存只有 1G，几个孤儿就卡死）。
func watchParent() {
	if os.Getenv("TVBRIDGE_KEEPALIVE") != "" {
		return
	}
	start := os.Getppid()
	go func() {
		for {
			time.Sleep(3 * time.Second)
			if os.Getppid() != start {
				os.Exit(0)
			}
		}
	}()
}

func emit(v any) {
	b, _ := json.Marshal(v)
	fmt.Println("BRIDGE " + string(b))
	os.Stdout.Sync()
}
