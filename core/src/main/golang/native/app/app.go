package app

import (
	"strconv"
	"strings"
	"sync"
	"time"
)

const perUserUidRange = 100000

var (
	appVersionName   string
	platformVersion  int
	installedAppsMu  sync.RWMutex
	installedAppsUid = map[int]string{}
	customUaMu       sync.RWMutex
	customUserAgent  string
)

func ApplyVersionName(versionName string) {
	appVersionName = versionName
}

func ApplyPlatformVersion(version int) {
	platformVersion = version
}

func VersionName() string {
	return appVersionName
}

func PlatformVersion() int {
	return platformVersion
}

func SetSubscriptionUserAgent(ua string) {
	customUaMu.Lock()
	customUserAgent = strings.TrimSpace(ua)
	customUaMu.Unlock()
}

func SubscriptionUserAgent() string {
	customUaMu.RLock()
	ua := customUserAgent
	customUaMu.RUnlock()
	if ua != "" {
		return ua
	}
	return "ClashMetaForAndroid/" + appVersionName
}

func NotifyInstallAppsChanged(uidList string) {
	uids := map[int]string{}

	for _, item := range strings.Split(uidList, ",") {
		kv := strings.Split(item, ":")
		if len(kv) == 2 {
			uid, err := strconv.Atoi(kv[0])
			if err != nil {
				continue
			}

			uids[uid] = kv[1]
		}
	}

	installedAppsMu.Lock()
	installedAppsUid = uids
	installedAppsMu.Unlock()
}

func QueryAppByUid(uid int) string {
	installedAppsMu.RLock()
	defer installedAppsMu.RUnlock()

	if pkg, ok := installedAppsUid[uid]; ok && pkg != "" {
		return pkg
	}

	// Fallback for Android dual-app / work-profile UIDs (userId * 100000 + appId)
	// on HyperOS, MIUI, ColorOS, Samsung Dual Messenger, etc.
	if uid >= perUserUidRange {
		appId := uid % perUserUidRange
		if pkg, ok := installedAppsUid[appId]; ok && pkg != "" {
			return pkg
		}
	}

	return ""
}

func NotifyTimeZoneChanged(name string, offset int) {
	time.Local = time.FixedZone(name, offset)
}
