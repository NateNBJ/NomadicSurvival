package nomadic_survival.integration;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import exerelin.campaign.MiningHelperLegacy;

public class Nexerelin {
    public static float getMiningStrength(CampaignFleetAPI fleet) {
        return MiningHelperLegacy.getFleetMiningStrength(fleet);
    }
}
