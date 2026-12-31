# Prove al computer, senza scheda. "make prove" fa tutto; "make schermo" compila lo schermo simulato; "make avviso" ridisegna main/avviso.bin,
# "make viaggio" rifà main/viaggio.bin dopo che è cambiato svolta.tsv.gz.
# Il programma vero, dentro l'emulatore di Espressif, lo prova emulata/accensione.py.
CXX ?= g++
CORE := ../components/minimap
OUT ?= /tmp/minimap-prove
SRC := $(wildcard $(CORE)/src/*.cpp)
FLAGS := -std=c++20 -Wall -Wextra -Wshadow -I$(CORE)/include -I.
SAFE := -O1 -g -fsanitize=address,undefined -fno-sanitize-recover=all
ESEMPI := esempi.tsv
SEMI ?= 1 2 3 4 5 6

.PHONY: prove schermo avviso viaggio
prove: $(OUT)/tentativi $(OUT)/dito $(OUT)/giro $(OUT)/velocita $(OUT)/svolta.tsv $(OUT)/avviso $(OUT)/messaggi $(OUT)/aggiornamenti $(OUT)/disegno $(OUT)/viaggio.tsv
	$(OUT)/tentativi
	$(OUT)/dito
	$(OUT)/giro $(OUT)/viaggio.tsv
	$(OUT)/velocita $(OUT)/svolta.tsv ../main/viaggio.bin prova
	$(OUT)/aggiornamenti
	$(OUT)/avviso prova $(OUT)/avviso.pgm
	$(OUT)/messaggi esempi $(ESEMPI)
	$(OUT)/messaggi rotti $(ESEMPI) 200000
	$(OUT)/disegno $(OUT)/viaggio.tsv 8 $(SEMI)

schermo: $(OUT)/schermo
avviso: $(OUT)/avviso
	$(OUT)/avviso ../main/avviso.bin
viaggio: $(OUT)/velocita $(OUT)/svolta.tsv
	$(OUT)/velocita $(OUT)/svolta.tsv ../main/viaggio.bin

$(OUT)/safe/%.o: $(CORE)/src/%.cpp
	@mkdir -p $(@D)
	$(CXX) $(FLAGS) $(SAFE) -MMD -c $< -o $@
$(OUT)/fast/%.o: $(CORE)/src/%.cpp
	@mkdir -p $(@D)
	$(CXX) $(FLAGS) -O2 -MMD -c $< -o $@

$(OUT)/messaggi: messaggi.cpp racconta.h $(SRC:$(CORE)/src/%.cpp=$(OUT)/safe/%.o)
	$(CXX) $(FLAGS) $(SAFE) $(filter %.cpp %.o,$^) -o $@
$(OUT)/disegno: disegno.cpp $(SRC:$(CORE)/src/%.cpp=$(OUT)/safe/%.o)
	$(CXX) $(FLAGS) $(SAFE) $(filter %.cpp %.o,$^) -o $@ -lpthread
$(OUT)/dito: dito.cpp $(SRC:$(CORE)/src/%.cpp=$(OUT)/safe/%.o)
	$(CXX) $(FLAGS) $(SAFE) $(filter %.cpp %.o,$^) -o $@ -lpthread
$(OUT)/giro: giro.cpp $(SRC:$(CORE)/src/%.cpp=$(OUT)/safe/%.o)
	$(CXX) $(FLAGS) $(SAFE) $(filter %.cpp %.o,$^) -o $@ -lpthread
$(OUT)/velocita: velocita.cpp $(SRC:$(CORE)/src/%.cpp=$(OUT)/safe/%.o)
	$(CXX) $(FLAGS) $(SAFE) $(filter %.cpp %.o,$^) -o $@ -lpthread
$(OUT)/%.tsv: %.tsv.gz
	@mkdir -p $(@D)
	gzip -dc $< > $@
$(OUT)/aggiornamenti: aggiornamenti.cpp ../main/updater.cpp ../main/updater.h finti/scheda.h
	@mkdir -p $(@D)
	$(CXX) $(FLAGS) $(SAFE) -Ifinti aggiornamenti.cpp ../main/updater.cpp -o $@
$(OUT)/tentativi: tentativi.cpp $(CORE)/include/minimap/attempts.h $(CORE)/include/minimap/boots.h
	@mkdir -p $(@D)
	$(CXX) $(FLAGS) $(SAFE) tentativi.cpp -o $@
$(OUT)/avviso: avviso.cpp $(SRC:$(CORE)/src/%.cpp=$(OUT)/safe/%.o)
	$(CXX) $(FLAGS) $(SAFE) $(filter %.cpp %.o,$^) -o $@
$(OUT)/schermo: schermo.cpp $(SRC:$(CORE)/src/%.cpp=$(OUT)/fast/%.o)
	$(CXX) $(FLAGS) -O2 $(filter %.cpp %.o,$^) -o $@ -lpthread

-include $(wildcard $(OUT)/safe/*.d $(OUT)/fast/*.d)
