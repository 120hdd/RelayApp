package core

import "testing"

func TestCountryPlace(t *testing.T) {
	fr, ok := CountryPlace("fr")
	if !ok || fr.Zone != "Europe/Paris" || fr.Lat < 48 || fr.Lat > 49 || fr.City != "Paris" {
		t.Fatalf("fr: %+v %v", fr, ok)
	}
	if uk, ok := CountryPlace("gb"); !ok || uk.Zone != "Europe/London" || uk.Country != "uk" {
		t.Fatalf("gb is the app's uk: %+v %v", uk, ok)
	}
	if au, _ := CountryPlace("AU"); au.Zone != "Australia/Sydney" {
		t.Fatalf("au: %+v", au)
	}
	if _, ok := CountryPlace("zz"); ok {
		t.Fatal("zz placed")
	}
}

func TestParsePlace(t *testing.T) {
	p, err := parsePlace([]byte(`{"success":true,"latitude":48.85,"longitude":2.35,"city":"Paris",` +
		`"country_code":"FR","timezone":{"id":"Europe/Paris"}}`))
	if err != nil || p.City != "Paris" || p.Country != "fr" || p.From != "lookup" {
		t.Fatalf("%+v %v", p, err)
	}
	if _, err := parsePlace([]byte(`{"success":false}`)); err == nil {
		t.Fatal("a refusal taken as a place")
	}
}

func TestPlaceForFallsBackToTheCountry(t *testing.T) {
	p, ok := PlaceFor(nil, "de", 0)
	if !ok || p.Zone != "Europe/Berlin" || p.From != "country" {
		t.Fatalf("%+v %v", p, ok)
	}
}
