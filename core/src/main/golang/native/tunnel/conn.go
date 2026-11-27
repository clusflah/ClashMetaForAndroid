package tunnel

import (
	"strconv"

	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/tunnel/statistic"
)

type ConnectionItem struct {
	ID              string   `json:"id"`
	Upload          int64    `json:"upload"`
	Download        int64    `json:"download"`
	Start           int64    `json:"start"`
	Network         string   `json:"network"`
	Type            string   `json:"type"`
	SourceIP        string   `json:"sourceIP"`
	SourcePort      string   `json:"sourcePort"`
	DestinationIP   string   `json:"destinationIP"`
	DestinationPort string   `json:"destinationPort"`
	Host            string   `json:"host"`
	SniffHost       string   `json:"sniffHost"`
	Process         string   `json:"process"`
	ProcessPath     string   `json:"processPath"`
	Uid             int64    `json:"uid"`
	Rule            string   `json:"rule"`
	RulePayload     string   `json:"rulePayload"`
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

	return result
}

func CloseConnection(id string) bool {
	closed := false
	statistic.DefaultManager.Range(func(c statistic.Tracker) bool {
		if c.ID() == id {
			_ = c.Close()
			closed = true
			return false
		}
		return true
	})
	return closed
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
