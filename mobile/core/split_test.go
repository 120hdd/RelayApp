package core

import (
	"os"
	"path/filepath"
	"reflect"
	"testing"
)

func TestNormalizeSplitEntry(t *testing.T) {
	good := map[string]string{
		"digikala.com":                   "digikala.com",
		"  https://WWW.Digikala.com/x?y": "www.digikala.com",
		"*.digikala.com":                 "digikala.com",
		".digikala.com":                  "digikala.com",
		"digikala.com.":                  "digikala.com",
		"digikala.com:443":               "digikala.com",
		"user@digikala.com":              "digikala.com",
		"ir":                             "ir",
		"ایران":                          "xn--mgba3a4f16a",
		"مثال.ایران":                     "xn--mgbh0fb.xn--mgba3a4f16a",
		"bücher.de":                      "xn--bcher-kva.de",
		"5.6.7.8":                        "5.6.7.8",
		"5.6.7.8:80":                     "5.6.7.8",
		"5.6.7.8/16":                     "5.6.0.0/16",
		"::ffff:5.6.7.8":                 "5.6.7.8",
	}
	for in, want := range good {
		got, err := NormalizeSplitEntry(in)
		if err != nil || got != want {
			t.Errorf("NormalizeSplitEntry(%q) = %q, %v; want %q", in, got, err, want)
		}
	}
	for _, in := range []string{"", "  ", "2001:db8::/32", "2001:db8::1", "a b.com",
		"-bad.com", "bad-.com", "*.", "http://", "x..com"} {
		if got, err := NormalizeSplitEntry(in); err == nil {
			t.Errorf("NormalizeSplitEntry(%q) = %q, want an error", in, got)
		}
	}
}

// The lists are kept in /lists for both apps and copied here only because Go
// embeds nothing from outside its module. A copy that drifted would have the
// phone and the desktop disagree about what is Iranian.
func TestListsMatchTheRepoCopy(t *testing.T) {
	for _, name := range []string{"iran-ipv4.txt", "iran-domains.txt", "iran-apps.txt", "country-geo.txt",
		"torrent-apps.txt", "ads.txt.gz"} {
		here, err := os.ReadFile(filepath.Join("lists", name))
		if err != nil {
			t.Fatal(err)
		}
		there, err := os.ReadFile(filepath.Join("..", "..", "lists", name))
		if err != nil {
			t.Skipf("no repo copy to compare with: %v", err)
		}
		if normalise(here) != normalise(there) {
			t.Errorf("mobile/core/lists/%s differs from lists/%s - run python lists/update.py, or ads.py", name, name)
		}
	}
}

// normalise ignores line endings, which git may have changed on checkout.
func normalise(b []byte) string {
	out := make([]byte, 0, len(b))
	for _, c := range b {
		if c != '\r' {
			out = append(out, c)
		}
	}
	return string(out)
}

func TestQuestionName(t *testing.T) {
	// A query for www.example.com, type A.
	q := []byte{0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0,
		3, 'w', 'w', 'w', 7, 'e', 'x', 'a', 'm', 'p', 'l', 'e', 3, 'c', 'o', 'm', 0,
		0, 1, 0, 1}
	if got := questionName(q); got != "www.example.com" {
		t.Errorf("questionName = %q", got)
	}
	if got := questionName(q[:8]); got != "" {
		t.Errorf("a short message should have no name, got %q", got)
	}
}

func TestIranCheck(t *testing.T) {
	got := IranCheck("https://foo.example/x, digikala.ir 2.144.5.0/24\n9.9.9.9;-bad.com،2001:db8::1 foo.example digikala.com",
		[]string{"digikala.com"}, []string{"mine.example"})
	want := IranChecked{Add: []string{"foo.example", "9.9.9.9"}, Back: []string{"digikala.com"},
		Covered: [][2]string{{"digikala.ir", "ir"}, {"2.144.5.0/24", "2.144.0.0/14"}},
		Bad:     []string{"-bad.com", "2001:db8::1"}}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("got  %+v\nwant %+v", got, want)
	}
	got = IranCheck("a.mine.example 9.9.9.1 9.0.0.0/8", nil, []string{"mine.example", "9.9.9.0/24"})
	if len(got.Covered) != 2 || len(got.Add) != 1 || got.Add[0] != "9.0.0.0/8" {
		t.Fatalf("%+v", got)
	}
}
