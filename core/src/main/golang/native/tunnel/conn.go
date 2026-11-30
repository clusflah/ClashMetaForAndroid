package tunnel

import (
	"sort"
	"strconv"

	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/tunnel/statistic"
)

// Cap returned items so UTF-16 Binder Parcel stays strictly < 250 KB and never triggers
// Android's 1 MiB TransactionTooLargeException even under extreme socket storms.
const maxBinderConnections = 500

type ConnectionItem struct {
	ID              string   `json:"id"`
	Upload          int64    `json:"upload"`
	Download        int64    `json:"download"`
	Start           int64    `json:"start"`
	Network         string   `json:"network"`
	Type            string   `json:"type"`
	SourceIP        string   `json:"sourceIP"`
	SourcePort      string   `json:"sourcePort"`
	DestinationIP   string   `json:"destinationIP,omitempty"`
	DestinationPort string   `json:"destinationPort"`
	Host            string   `json:"host,omitempty"`
	SniffHost       string   `json:"sniffHost,omitempty"`
	Process         string   `json:"process,omitempty"`
	ProcessPath     string   `json:"processPath,omitempty"`
	Uid             int64    `json:"uid,omitempty"`
	Rule            string   `json:"rule"`
	RulePayload     string   `json:"rulePayload,omitempty"`
	Chains          []string `json:"chains"`
}

func QueryConnections() []*ConnectionItem {
	result := make([]*ConnectionItem, 0, 64)

	statistic.DefaultManager.Range(func(c statistic.Tracker) bool {
		info := c.Info()
		if info == nil {
			return true
		}

		item := &ConnectionItem{
			ID:          c.ID(),
			Upload:      info.UploadTotal.Load(),
			Download:    info.DownloadTotal.Load(),
			Start:       info.Start.UnixMilli(),
			Rule:        info.Rule,
			RulePayload: info.RulePayload,
			Chains:      append([]string(nil), info.Chain...),
		}

		if m := info.Metadata; m != nil {
			item.Network = m.NetWork.String()
			item.Type = m.Type.String()
			if m.SrcIP.IsValid() {
				item.SourceIP = m.SrcIP.String()
			}
			if m.DstIP.IsValid() {
				item.DestinationIP = m.DstIP.String()
			}
			item.SourcePort = strconv.FormatUint(uint64(m.SrcPort), 10)
			item.DestinationPort = strconv.FormatUint(uint64(m.DstPort), 10)
			item.Host = m.Host
			item.SniffHost = m.SniffHost
			item.Process = m.Process
			item.ProcessPath = m.ProcessPath
			item.Uid = int64(m.Uid)
		}

		result = append(result, item)
		return true
	})

	if len(result) > maxBinderConnections {
		sort.Slice(result, func(i, j int) bool {
			return result[i].Start > result[j].Start
		})
		result = result[:maxBinderConnections]
	}

	return result
}

func CloseConnection(id string) bool {
	if c := statistic.DefaultManager.Get(id); c != nil {
		_ = c.Close()
		return true
	}
	return false
}

func CloseAllConnections() {
	statistic.DefaultManager.Range(func(c statistic.Tracker) bool {
		_ = c.Close()
		return true
	})
}

func closeMatch(filter func(conn C.Connection) bool) {
	statistic.DefaultManager.Range(func(c statistic.Tracker) bool {
		if filter(c) {
			_ = c.Close()
		}
		return true
	})
}

func closeConnByGroup(name string) {
	closeMatch(func(conn C.Connection) bool {
		for _, c := range conn.Chains() {
			if c == name {
				return true
			}
		}

		return false
	})
}
