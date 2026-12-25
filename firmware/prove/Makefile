# Prove al computer, senza scheda. "make prove" fa tutto; "make schermo" compila lo schermo simulato.
CXX ?= g++
CORE := ../components/minimap
OUT ?= /tmp/minimap-prove
SRC := $(wildcard $(CORE)/src/*.cpp)
FLAGS := -std=c++20 -Wall -Wextra -Wshadow -I$(CORE)/include -I.
SAFE := -O1 -g -fsanitize=address,undefined -fno-sanitize-recover=all
ESEMPI := esempi.tsv

.PHONY: prove schermo
prove: $(OUT)/messaggi $(OUT)/aggiornamenti
	$(OUT)/aggiornamenti
	$(OUT)/messaggi esempi $(ESEMPI)
	$(OUT)/messaggi rotti $(ESEMPI) 200000

schermo: $(OUT)/schermo

$(OUT)/safe/%.o: $(CORE)/src/%.cpp
	@mkdir -p $(@D)
	$(CXX) $(FLAGS) $(SAFE) -MMD -c $< -o $@
$(OUT)/fast/%.o: $(CORE)/src/%.cpp
	@mkdir -p $(@D)
	$(CXX) $(FLAGS) -O2 -MMD -c $< -o $@

$(OUT)/messaggi: messaggi.cpp racconta.h $(SRC:$(CORE)/src/%.cpp=$(OUT)/safe/%.o)
	$(CXX) $(FLAGS) $(SAFE) $(filter %.cpp %.o,$^) -o $@
$(OUT)/aggiornamenti: aggiornamenti.cpp ../main/updater.cpp ../main/updater.h finti/scheda.h
	@mkdir -p $(@D)
	$(CXX) $(FLAGS) $(SAFE) -Ifinti aggiornamenti.cpp ../main/updater.cpp -o $@
$(OUT)/schermo: schermo.cpp $(SRC:$(CORE)/src/%.cpp=$(OUT)/fast/%.o)
	$(CXX) $(FLAGS) -O2 $(filter %.cpp %.o,$^) -o $@ -lpthread

-include $(wildcard $(OUT)/safe/*.d $(OUT)/fast/*.d)
