package nomadic_survival.campaign.rulecmd;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.rulecmd.BaseCommandPlugin;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import com.fs.starfarer.api.util.Misc;
import nomadic_survival.CampaignScript;
import nomadic_survival.ModPlugin;
import nomadic_survival.Util;
import nomadic_survival.campaign.intel.OperationIntel;

import java.util.List;
import java.util.Map;

import static nomadic_survival.campaign.intel.OperationIntel.BATCH_LIMIT;

public class SUN_NS_ShowAvailablePlanetaryOperations extends BaseCommandPlugin {
    public static final String OPTION_ID = "sun_ns_marketConsiderOps";

    static boolean isPlanetOpsAlreadyListed = false;

    public static boolean isPlanetOpsAlreadyListed() {
        return isPlanetOpsAlreadyListed;
    }
    public static void setPlanetOpsAlreadyListed(boolean planetOpsAlreadyListed) {
        isPlanetOpsAlreadyListed = planetOpsAlreadyListed;
    }

    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Misc.Token> params, Map<String, MemoryAPI> memoryMap) {
        if (dialog == null) return false;

        TextPanelAPI text = dialog.getTextPanel();
        PlanetAPI planet = Util.getInteractionPlanet(dialog);
        List<OperationIntel> operations = Util.getOperationsAvailableAtPlanet(planet, true);
        boolean hasFirstTimeData = false, hasFirstTimeSP = false;

        if(operations == null) return false;

        for(OperationIntel op : operations) {
            if(op.isFirstTimeVisitRewardAvailable()) {
                dialog.setOptionColor(OPTION_ID, Misc.getHighlightColor());
            }
//            if(op.isNotYetVisited()) {
//                if(op.getType().getFirstVisitData() > 0) hasFirstTimeData = true;
//                if(op.getType().getOccurrenceLimit() == 1) hasFirstTimeSP = true;
//            }
        }

//        if(hasFirstTimeSP) {
//            dialog.setOptionColor(OPTION_ID, Misc.getStoryOptionColor());
//        } else if(hasFirstTimeData) {
//            dialog.setOptionColor(OPTION_ID, Util.getAnomalyDataColor());
//        }

        if(!isPlanetOpsAlreadyListed()) {
            if (planet == null) {
                return false;
            } else if (Util.isPlanetColonizedByNPC(planet)) {
                text.addPara("Opportunities for planetary operations on " + planet.getName() + ":");
            } else {
                text.addPara("While exploring " + planet.getName() + ", your survey team discovered the following " +
                        "opportunities for planetary operations:");
            }

            TooltipMakerAPI tt = text.beginTooltip();

            for (OperationIntel op : operations) {
                String outputName = op.getType().getOutput().getLowerCaseName().toLowerCase(); // getLowerCaseName doesn't always do its job the way I'd expect

                if(op.getType().getOutputID().equals(Commodities.PARTS)) outputName = "Domain-grade parts"; // "Domain" is a proper noun

                if(op.getType().isRefitOp()) {
                    CampaignScript.setShouldActivateFreeRefitState(true);

                    // This op is irrelevant if the planet has a market, so don't show it
                    if(planet.getMarket() != null && !planet.getMarket().isPlanetConditionMarketOnly()) continue;
                }

                TooltipMakerAPI iwt = tt.beginImageWithText(op.getIcon(), 20);
                String profit = ModPlugin.SHOW_EXTRA_INFO_ABOUT_PROFITABILITY
                        ? " (" + op.getProfitabilityString(BATCH_LIMIT, op.isAbundanceAvailable()).replace("%", "%%") + ")" : "";
                iwt.addPara(op.getType().getPlaceDesc() + profit, 3, Misc.getTextColor(), Misc.getButtonTextColor(), outputName);
                tt.addImageWithText(0);
            }

            text.addTooltip();

            setPlanetOpsAlreadyListed(true);

            return true;
        }

        return false;
    }

    @Override
    public boolean doesCommandAddOptions() {
        return false;
    }
}
