package io.github.zeralius.edibridge.service;

/** Example bodies for the API documentation (Swagger UI's "Try it out"). Made-up data. */
final class Examples {

  private Examples() {}

  /**
   * A small, valid despatch advice: one pallet, one article. GS1 numbers use the demo prefix 952.
   */
  static final String DESADV =
      """
      UNA:+.? '
      UNB+UNOC:3+9520000000011:14+9520000000028:14+261214:0915+DSP0000900++DESADV'
      UNH+1+DESADV:D:96A:UN:EAN005'
      BGM+351+DES-2026-0900+9'
      DTM+137:20261214:102'
      RFF+ON:PO-77900'
      NAD+SU+9520000000011::9++Musterwerk Lebensmittel GmbH'
      NAD+DP+9520000000028::9++Beispiel Logistik GmbH'
      CPS+1'
      PAC+1++201'
      PCI+33E'
      GIN+BJ+395200000000000036'
      LIN+1++9521234000105:SRV'
      QTY+12:480:PCE'
      CNT+2:1'
      UNT+14+1'
      UNZ+1+DSP0000900'
      """;

  /** A small, valid shipment: one pallet for a customer without a GLN. */
  static final String SHIPMENT =
      """
      {
        "number": "SHP-2026-0900",
        "pickupDate": "2026-12-22T08:00",
        "deliveryDate": "2026-12-23",
        "carrier": { "gln": "9520000000042", "name": "Spedition Probe KG" },
        "pickup": {
          "gln": "9520000000028", "name": "Beispiel Logistik GmbH",
          "street": "Lagerweg 5", "postcode": "67890", "city": "Probedorf", "country": "DE"
        },
        "delivery": {
          "name": "Hofladen Müller",
          "street": "Dorfstraße 3", "postcode": "12345", "city": "Musterstadt", "country": "DE"
        },
        "pallets": [
          {
            "sscc": "395200000000000067", "packageType": "201", "grossWeightKg": 412.5,
            "cartons": 40, "goods": "Haferflocken 500 g"
          }
        ]
      }
      """;
}
